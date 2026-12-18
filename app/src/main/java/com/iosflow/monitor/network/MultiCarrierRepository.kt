package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CarrierRepository
import com.iosflow.monitor.model.QueryResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified multi-carrier repository routing traffic queries to the respective carrier client,
 * serializing per-account queries and forwarding auto-renewed cookies across callers.
 */
object MultiCarrierRepository : CarrierRepository {

    private data class ForwardedCredentials(
        val knownCookies: Set<String> = emptySet(),
        val latestCookie: String = "",
        val knownTokens: Set<String> = emptySet(),
        val latestToken: String = "",
        val latestAppId: String = "",
        val latestExtraJson: String = ""
    )

    data class AssetPolicyConfig(
        val queryBalance: Boolean = true,
        val limitBalance: Boolean = true,
        val queryPoints: Boolean = true,
        val limitPoints: Boolean = true
    )

    data class AssetFetchPlan(
        val fetchBalance: Boolean,
        val fetchPoints: Boolean
    )

    private const val ASSET_LIMIT_TTL_MS = 30 * 60_000L
    private const val MAX_HISTORY_PER_FIELD = 8
    private val accountMutexes = ConcurrentHashMap<String, Mutex>()
    private val forwardedByAccount = ConcurrentHashMap<String, ForwardedCredentials>()
    private val lastBalanceFetchMsByAccount = ConcurrentHashMap<String, Long>()
    private val lastPointsFetchMsByAccount = ConcurrentHashMap<String, Long>()
    private val forceAssetFetchAccounts = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var assetPolicyConfig = AssetPolicyConfig()

    fun updateAssetPolicyConfig(
        queryBalance: Boolean,
        limitBalance: Boolean,
        queryPoints: Boolean,
        limitPoints: Boolean
    ) {
        assetPolicyConfig = AssetPolicyConfig(
            queryBalance = queryBalance,
            limitBalance = limitBalance,
            queryPoints = queryPoints,
            limitPoints = limitPoints
        )
    }

    fun currentAssetPolicyConfig(): AssetPolicyConfig = assetPolicyConfig

    fun markForceFreshAssets(accountId: String) {
        if (accountId.isNotBlank()) {
            forceAssetFetchAccounts.add(accountId)
        }
    }

    fun resetAllAssetRateLimits() {
        lastBalanceFetchMsByAccount.clear()
        lastPointsFetchMsByAccount.clear()
    }

    fun resolveAssetFetchPlan(
        accountId: String,
        nowMs: Long = System.currentTimeMillis()
    ): AssetFetchPlan {
        val cfg = assetPolicyConfig
        val force = if (accountId.isNotBlank()) forceAssetFetchAccounts.remove(accountId) else false
        val fetchBal = when {
            !cfg.queryBalance -> false
            force || !cfg.limitBalance || accountId.isBlank() -> true
            else -> {
                val last = lastBalanceFetchMsByAccount[accountId] ?: 0L
                last <= 0L || (nowMs - last >= ASSET_LIMIT_TTL_MS)
            }
        }
        val fetchPts = when {
            !cfg.queryPoints -> false
            force || !cfg.limitPoints || accountId.isBlank() -> true
            else -> {
                val last = lastPointsFetchMsByAccount[accountId] ?: 0L
                last <= 0L || (nowMs - last >= ASSET_LIMIT_TTL_MS)
            }
        }
        return AssetFetchPlan(fetchBalance = fetchBal, fetchPoints = fetchPts)
    }

    fun markAssetsFetched(
        accountId: String,
        fetchedBalance: Boolean,
        fetchedPoints: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (accountId.isBlank()) return
        if (fetchedBalance) lastBalanceFetchMsByAccount[accountId] = nowMs
        if (fetchedPoints) lastPointsFetchMsByAccount[accountId] = nowMs
    }

    suspend fun <T> withAccountLock(accountId: String, block: suspend () -> T): T {
        val accountKey = accountId.ifBlank { "_anon" }
        val mutex = accountMutexes.computeIfAbsent(accountKey) { Mutex() }
        return mutex.withLock { block() }
    }

    fun resolveEffectiveAccount(account: CarrierAccount): CarrierAccount {
        if (account.id.isBlank()) return account
        val fwd = forwardedByAccount[account.id] ?: return account
        val nextCookie = if (fwd.latestCookie.isNotBlank() &&
            account.cookie.isNotBlank() &&
            (account.cookie in fwd.knownCookies || account.cookie == fwd.latestCookie)
        ) {
            fwd.latestCookie
        } else {
            account.cookie
        }
        val nextToken = if (fwd.latestToken.isNotBlank() &&
            account.token.isNotBlank() &&
            (account.token in fwd.knownTokens || account.token == fwd.latestToken)
        ) {
            fwd.latestToken
        } else {
            account.token
        }
        val nextAppId = if (fwd.latestAppId.isNotBlank() && account.appId.isBlank()) fwd.latestAppId else account.appId
        val nextExtra = if (fwd.latestExtraJson.isNotBlank() && account.extraJson.isBlank()) fwd.latestExtraJson else account.extraJson
        return if (nextCookie == account.cookie &&
            nextToken == account.token &&
            nextAppId == account.appId &&
            nextExtra == account.extraJson
        ) {
            account
        } else {
            account.copy(
                cookie = nextCookie,
                token = nextToken,
                appId = nextAppId,
                extraJson = nextExtra
            )
        }
    }

    fun recordCredentialRotation(
        accountId: String,
        previousCookie: String,
        updatedCookie: String?,
        previousToken: String = "",
        updatedToken: String? = null,
        updatedAppId: String? = null,
        updatedExtraJson: String? = null
    ) {
        if (accountId.isBlank()) return
        val newCookie = updatedCookie?.trim().orEmpty()
        val newToken = updatedToken?.trim().orEmpty()
        val newAppId = updatedAppId?.trim().orEmpty()
        val newExtra = updatedExtraJson?.trim().orEmpty()
        if (newCookie.isEmpty() && newToken.isEmpty() && newAppId.isEmpty() && newExtra.isEmpty()) return

        forwardedByAccount.compute(accountId) { _, prev ->
            val prevKnownCookies = prev?.knownCookies.orEmpty()
            val prevKnownTokens = prev?.knownTokens.orEmpty()
            val mergedCookies = LinkedHashSet<String>(prevKnownCookies).apply {
                if (newCookie.isNotEmpty()) {
                    if (previousCookie.isNotBlank()) add(previousCookie)
                    add(newCookie)
                }
            }.toList().takeLast(MAX_HISTORY_PER_FIELD).toSet()
            val mergedTokens = LinkedHashSet<String>(prevKnownTokens).apply {
                if (newToken.isNotEmpty()) {
                    if (previousToken.isNotBlank()) add(previousToken)
                    add(newToken)
                }
            }.toList().takeLast(MAX_HISTORY_PER_FIELD).toSet()
            ForwardedCredentials(
                knownCookies = mergedCookies,
                latestCookie = newCookie.ifEmpty { prev?.latestCookie.orEmpty() },
                knownTokens = mergedTokens,
                latestToken = newToken.ifEmpty { prev?.latestToken.orEmpty() },
                latestAppId = newAppId.ifEmpty { prev?.latestAppId.orEmpty() },
                latestExtraJson = newExtra.ifEmpty { prev?.latestExtraJson.orEmpty() }
            )
        }
    }

    fun invalidateAccount(accountId: String, phone: String = "") {
        if (accountId.isNotBlank()) {
            forwardedByAccount.remove(accountId)
            lastBalanceFetchMsByAccount.remove(accountId)
            lastPointsFetchMsByAccount.remove(accountId)
            forceAssetFetchAccounts.remove(accountId)
            accountMutexes.remove(accountId)
            MobileSilentReauthHelper.clearHardFail(accountId)
        }
        MobileClient.invalidateAccountCache(accountId, phone)
        UnicomClient.invalidateAccountCache(accountId)
    }

    internal fun clearForwardedCacheForTest() {
        forwardedByAccount.clear()
    }

    override suspend fun queryFlow(account: CarrierAccount): QueryResult {
        return withAccountLock(account.id) {
            val effectiveAccount = resolveEffectiveAccount(account)

            val result = when (effectiveAccount.carrier) {
                Carrier.UNICOM -> UnicomClient.queryFlow(effectiveAccount)
                Carrier.TELECOM -> TelecomClient.queryFlow(effectiveAccount)
                Carrier.MOBILE -> MobileClient.queryFlow(effectiveAccount)
            }

            if (account.id.isNotBlank()) {
                when (result) {
                    is QueryResult.Success -> {
                        recordCredentialRotation(
                            accountId = account.id,
                            previousCookie = effectiveAccount.cookie,
                            updatedCookie = result.snapshot.updatedCookie,
                            previousToken = effectiveAccount.token,
                            updatedToken = result.snapshot.updatedToken
                        )
                    }
                    is QueryResult.Error -> {
                        if (!result.updatedCookie.isNullOrBlank() || !result.updatedToken.isNullOrBlank()) {
                            recordCredentialRotation(
                                accountId = account.id,
                                previousCookie = effectiveAccount.cookie,
                                updatedCookie = result.updatedCookie,
                                previousToken = effectiveAccount.token,
                                updatedToken = result.updatedToken
                            )
                        }
                    }
                }
            }
            result
        }
    }
}
