package dev.mochiplay.applemusic.account

sealed class AccountException(message: String) : Exception(message)

class ErrCredentialLocked : AccountException("Credential key unavailable or mismatched")
class ErrCredentialCorrupt : AccountException("Invalid or damaged account data")
class ErrTwoFactorRequired : AccountException("Two-factor authentication required")
class ErrTwoFactorCodeRejected : AccountException("Two-factor code rejected")
class ErrSessionExpired : AccountException("Store session expired")
class ErrDeviceLimitReached : AccountException("Device slot limit reached (3058)")
class ErrSubscriptionInactive : AccountException("Apple Music subscription inactive")
class ErrReauthRequired : AccountException("Fresh user authorization required")
class ErrInvalidStoreResponse : AccountException("Invalid Apple Music account response")
