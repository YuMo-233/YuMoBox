package com.example.yumoflatimagemanager.auth

/**
 * 令牌安全落盘的最小契约。生产实现走 EncryptedSharedPreferences（Android Keystore AES-GCM），
 * 单测注入内存实现。**绝不进 SQLite / 状态文件 / 同步白名单**。
 */
interface SecureTokenStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}

/**
 * 阿里云盘令牌门面：负责 key 命名、滚动刷新覆盖写回、登出清理。
 *
 * 阿里云盘 refresh_token 是**滚动签发**——每次刷新后旧值即失效，
 * 因此 [saveRefreshToken] 必须**覆盖写回**最新值，不能累加。
 */
class AliyunTokenStore(private val secure: SecureTokenStore) {

    fun saveRefreshToken(accountId: String, refreshToken: String) {
        secure.write(key(accountId), refreshToken)
    }

    fun loadRefreshToken(accountId: String): String? = secure.read(key(accountId))

    /** 是否有可用的 refresh_token（未授权返回 false）。 */
    fun hasRefreshToken(accountId: String): Boolean = secure.read(key(accountId)) != null

    /** 登出：删除该账号的 refresh_token。 */
    fun deleteRefreshToken(accountId: String) {
        secure.delete(key(accountId))
    }

    fun key(accountId: String): String = "aliyun_refresh_token::" + accountId
}

/** auth_ref 指针：只存"凭证在哪"，绝不存令牌本身。 */
const val ALIYUN_AUTH_REF = "aliyun_secure_store"

/** auth_ref 指针（生产实现，指向加密存储）。 */
fun aliyunAuthRefPointer(): String = ALIYUN_AUTH_REF
