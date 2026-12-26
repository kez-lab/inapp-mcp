package io.github.kezlab.inappmcp.sample.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UserRole {
  MEMBER,
  VIP,
}

data class AuthUser(
  val id: String,
  val name: String,
  val email: String,
  val role: UserRole,
  val token: String,
)

sealed interface AuthState {
  data object LoggedOut : AuthState
  data class LoggedIn(val user: AuthUser) : AuthState
  data class SessionExpired(val reason: String) : AuthState
}

class AuthSessionStore {
  private val _state = MutableStateFlow<AuthState>(AuthState.LoggedOut)
  val state: StateFlow<AuthState> = _state.asStateFlow()

  fun login(email: String, password: String): Result<AuthUser> {
    if (email.isBlank() || password.length < 4) {
      return Result.failure(IllegalArgumentException("이메일과 4자 이상 비밀번호를 입력해 주세요."))
    }
    val role = if (email.contains("vip", ignoreCase = true)) UserRole.VIP else UserRole.MEMBER
    val user = AuthUser(
      id = if (role == UserRole.VIP) "u-vip-001" else "u-mem-001",
      name = email.substringBefore("@").ifBlank { "사용자" },
      email = email.trim(),
      role = role,
      token = "jwt_${role.name.lowercase()}_${System.currentTimeMillis()}",
    )
    _state.value = AuthState.LoggedIn(user)
    return Result.success(user)
  }

  fun autoLogin(role: UserRole, customName: String? = null): AuthUser {
    val user = when (role) {
      UserRole.VIP -> AuthUser(
        id = "u-vip-900",
        name = customName?.takeIf { it.isNotBlank() } ?: "김민지 (VIP)",
        email = "vip@kezlab.dev",
        role = UserRole.VIP,
        token = "mcp_token_vip_active",
      )
      UserRole.MEMBER -> AuthUser(
        id = "u-mem-100",
        name = customName?.takeIf { it.isNotBlank() } ?: "박서준",
        email = "member@kezlab.dev",
        role = UserRole.MEMBER,
        token = "mcp_token_member_active",
      )
    }
    _state.value = AuthState.LoggedIn(user)
    return user
  }

  fun expireSession(reason: String) {
    _state.value = AuthState.SessionExpired(reason)
  }

  fun logout() {
    _state.value = AuthState.LoggedOut
  }

  fun restore(saved: AuthState) {
    _state.value = saved
  }

  fun currentUserOrNull(): AuthUser? = (_state.value as? AuthState.LoggedIn)?.user
}
