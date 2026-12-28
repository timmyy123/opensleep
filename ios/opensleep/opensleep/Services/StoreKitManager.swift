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

    #if DEBUG && DEBUG_PREMIUM
    /// Premium without a purchase in a debug build made with the DEBUG_PREMIUM compilation condition.
    private static let debugPremium = true
    #elseif DEBUG
    /// Premium without a purchase in a debug build started with DEBUG_PREMIUM=1, like the Android debug build's switch.
    private static let debugPremium = ProcessInfo.processInfo.environment["DEBUG_PREMIUM"] == "1"
    #else
    private static let debugPremium = false
    #endif

    private var transactionListenerTask: Task<Void, Never>? = nil

    init() {
        // Fast optimistic initial state from local cache
        self.isPremium = cachedIsPremium || Self.debugPremium

        // Start background transaction listener for real-time StoreKit updates
        transactionListenerTask = listenForTransactions()

        // Check current entitlements and load product details. No AppStore.sync() here: StoreKit already has
        // every transaction on a reinstall or new device, and Apple says to sync only on an explicit user
        // action (the Restore button).
        Task {
            await updatePurchasedStatus()
            await loadProduct()
        }
    }
    
    deinit {
        transactionListenerTask?.cancel()
    }
    
    /// Loads the product details from the App Store to fetch the live localized price
    func loadProduct() async {
        guard product == nil, !isLoadingProduct else { return }
        isLoadingProduct = true
        defer { isLoadingProduct = false }

        do {
            let products = try await Product.products(for: [Self.lifetimeProductID])
            if let found = products.first {
                self.product = found
            }
        } catch {
            print("[StoreKitManager] Failed to load product: \(error.localizedDescription)")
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
    
    /// Checks all current entitlements to automatically restore purchases across devices / app reinstalls.
    /// currentEntitlements is StoreKit's source of truth: it holds the lifetime unlock until it is refunded or revoked.
    func updatePurchasedStatus() async {
        var hasLifetimeAccess = false

        for await result in Transaction.currentEntitlements {
            if case .verified(let transaction) = result,
               transaction.productID == Self.lifetimeProductID,
               transaction.revocationDate == nil {
                hasLifetimeAccess = true
                break
            }
        }

        self.isPremium = hasLifetimeAccess || Self.debugPremium
        self.cachedIsPremium = hasLifetimeAccess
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
