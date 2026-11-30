package dev.appmonitor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class AppLock(private val verify: (String) -> Boolean = AdminPassword::matches) : ViewModel() {
    var unlocked by mutableStateOf(false)
        private set
    var visit by mutableIntStateOf(0)
        private set

    fun lock() {
        visit++
        unlocked = false
    }

    suspend fun unlock(password: String, fromVisit: Int): Boolean {
        val matches = withContext(Dispatchers.Default) { verify(password) }
        if (!matches || visit != fromVisit) return false
        unlocked = true
        return true
    }
}

internal object AdminPassword {
    private val salt = Base64.getDecoder().decode("usjSapczyuS4+Dy80MGTmQ==")
    private val verifier = Base64.getDecoder().decode("Xe3DjpYp5dluD9ubz5JsLKz8JezJVSeH/ju5gI9p+aQ=")

    fun matches(input: String): Boolean {
        val chars = input.toCharArray()
        val spec = PBEKeySpec(chars, salt, 600_000, verifier.size * 8)
        chars.fill('\u0000')
        return try {
            val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            MessageDigest.isEqual(derived, verifier)
        } finally {
            spec.clearPassword()
        }
    }
}
