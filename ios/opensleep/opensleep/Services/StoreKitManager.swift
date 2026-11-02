import Foundation
import StoreKit
import SwiftUI
import Combine

@MainActor
final class StoreKitManager: ObservableObject {
    static let shared = StoreKitManager()
    
    // Product identifier for one-time Lifetime Unlock
    static let lifetimeProductID = "opensleep_lifetime_premium"
    
    @Published var isPremium: Bool = false
    @Published var product: Product? = nil
    @Published var isLoadingProduct: Bool = false
    @Published var isPurchasing: Bool = false
    @Published var isRestoring: Bool = false
    // Localizable.xcstrings keys, or StoreKit's own already-localized error text.
    @Published var statusMessage: String? = nil
    @Published var errorMessage: String? = nil
    
    @AppStorage("opensleep_is_premium_lifetime") private var cachedIsPremium: Bool = false
    @AppStorage("opensleep_first_launch_restore_done") private var firstLaunchRestoreDone: Bool = false

    private var transactionListenerTask: Task<Void, Never>? = nil

    init() {
        // Fast optimistic initial state from local cache
        self.isPremium = cachedIsPremium

        // Start background transaction listener for real-time StoreKit updates
        transactionListenerTask = listenForTransactions()

        // Check current entitlements and load product details
        Task {
            await updatePurchasedStatus()
            await restoreOnFirstLaunch()
            await loadProduct()
        }
    }

    /// One restore on the first launch of a fresh install: sync the App Store transaction history for this
    /// Apple ID so an existing lifetime purchase unlocks without a Restore tap.
    private func restoreOnFirstLaunch() async {
        guard !firstLaunchRestoreDone, !isPremium else { return }
        firstLaunchRestoreDone = true
        try? await AppStore.sync()
        await updatePurchasedStatus()
    }
    
    deinit {
        transactionListenerTask?.cancel()
    }
    
    /// Loads the product details from the App Store to fetch the live localized price
    func loadProduct() async {
        guard product == nil, !isLoadingProduct else { return }
        isLoadingProduct = true
        defer { isLoadingProduct = false }

        // The App Store can answer empty or fail for a while (e.g. right after launch), so retry before
        // leaving the paywall on its manual retry button.
        for attempt in 0..<3 {
            if attempt > 0 {
                try? await Task.sleep(for: .seconds(2 * attempt))
            }
            do {
                if let found = try await Product.products(for: [Self.lifetimeProductID]).first {
                    product = found
                    return
                }
                print("[StoreKitManager] App Store returned no product (attempt \(attempt + 1))")
            } catch {
                print("[StoreKitManager] Failed to load product: \(error.localizedDescription)")
            }
        }
    }
    
    /// Purchases the Lifetime Unlock non-consumable product
    func purchase() async -> Bool {
        if self.product == nil {
            await loadProduct()
        }
        guard let product = self.product else {
            self.errorMessage = "store_error_connect"
            return false
        }
        
        isPurchasing = true
        errorMessage = nil
        defer { isPurchasing = false }
        
        do {
            let result = try await product.purchase()
            switch result {
            case .success(let verification):
                let transaction = try checkVerified(verification)
                await transaction.finish()
                await updatePurchasedStatus()
                return true
                
            case .userCancelled:
                return false
                
            case .pending:
                self.statusMessage = "store_pending"
                return false
                
            @unknown default:
                return false
            }
        } catch {
            self.errorMessage = error.localizedDescription
            return false
        }
    }
    
    /// Restores purchases by syncing with the App Store and re-evaluating active entitlements
    func restorePurchases() async {
        isRestoring = true
        errorMessage = nil
        statusMessage = nil
        defer { isRestoring = false }
        
        var syncError: Error?
        do {
            try await AppStore.sync()
        } catch {
            syncError = error
        }
        // Check even when the sync failed: the transactions already on this device may hold the purchase.
        await updatePurchasedStatus()
        if isPremium {
            statusMessage = "store_restored"
        } else if let syncError {
            errorMessage = syncError.localizedDescription
        } else {
            statusMessage = "store_no_purchases"
        }
        await loadProduct()
    }
    
    /// Re-reads this Apple ID's transactions to restore purchases across devices / app reinstalls.
    /// The lifetime unlock is only taken away when the App Store reports the purchase refunded or revoked:
    /// an empty answer (App Store unreachable, transactions not synced yet) keeps the premium this device had.
    func updatePurchasedStatus() async {
        switch await lifetimeOwnership() {
        case .owned:
            isPremium = true
            cachedIsPremium = true
        case .revoked:
            isPremium = false
            cachedIsPremium = false
        case .unknown:
            break
        }
    }

    private enum Ownership { case owned, revoked, unknown }

    // Unverified transactions count too: a failed signature check (e.g. a wrong device clock) must not lock a
    // buyer out of a one-time unlock.
    private func lifetimeOwnership() async -> Ownership {
        for await result in Transaction.currentEntitlements {
            let transaction = result.unsafePayloadValue
            if transaction.productID == Self.lifetimeProductID && transaction.revocationDate == nil {
                return .owned
            }
        }
        // currentEntitlements leaves out refunded purchases, and can come back empty before the device has
        // synced; the latest transaction for the product tells those apart.
        if let latest = await Transaction.latest(for: Self.lifetimeProductID) {
            return latest.unsafePayloadValue.revocationDate == nil ? .owned : .revoked
        }
        return .unknown
    }
    
    /// Listens for external transaction updates (e.g. Family Sharing, outside device purchases, approvals)
    private func listenForTransactions() -> Task<Void, Never> {
        Task.detached(priority: .background) { [weak self] in
            for await result in Transaction.updates {
                do {
                    let transaction = try self?.checkVerified(result)
                    if let transaction {
                        await transaction.finish()
                        await self?.updatePurchasedStatus()
                    }
                } catch {
                    print("[StoreKitManager] Transaction update verification failed: \(error)")
                }
            }
        }
    }
    
    nonisolated private func checkVerified<T>(_ result: VerificationResult<T>) throws -> T {
        switch result {
        case .unverified(_, let error):
            throw error
        case .verified(let safe):
            return safe
        }
    }
}
