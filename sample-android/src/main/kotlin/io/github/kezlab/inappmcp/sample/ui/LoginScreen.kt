package io.github.kezlab.inappmcp.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kezlab.inappmcp.sample.auth.AuthState
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigo
import io.github.kezlab.inappmcp.sample.ui.theme.BrandIndigoSoft
import io.github.kezlab.inappmcp.sample.ui.theme.CrimsonBg
import io.github.kezlab.inappmcp.sample.ui.theme.CrimsonError
import io.github.kezlab.inappmcp.sample.ui.theme.InkSecondary

@Composable
fun LoginScreen(
  authState: AuthState,
  onLogin: (email: String, password: String) -> Result<*>,
) {
  var email by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(horizontal = 24.dp, vertical = 32.dp)
      .testTag("login_screen"),
    verticalArrangement = Arrangement.Center,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = Icons.Outlined.Lock,
        contentDescription = null,
        tint = BrandIndigo,
        modifier = Modifier
          .background(BrandIndigoSoft, RoundedCornerShape(12.dp))
          .padding(10.dp),
      )
      Column {
        Text(
          text = "ShopMcp",
          style = MaterialTheme.typography.headlineSmall,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "In-App MCP 테스트 샘플 스토어",
          style = MaterialTheme.typography.bodyMedium,
          color = InkSecondary,
        )
      }
    }

    Spacer(modifier = Modifier.height(24.dp))

    if (authState is AuthState.SessionExpired) {
      Card(
        colors = CardDefaults.cardColors(containerColor = CrimsonBg),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
          .fillMaxWidth()
          .padding(bottom = 16.dp)
          .testTag("session_expired_banner"),
      ) {
        Row(
          modifier = Modifier.padding(14.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = CrimsonError,
          )
          Column {
            Text(
              text = "세션이 만료되었습니다",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Bold,
              color = CrimsonError,
            )
            Text(
              text = authState.reason,
              style = MaterialTheme.typography.bodySmall,
              color = CrimsonError,
            )
          }
        }
      }
    }

    Card(
      shape = RoundedCornerShape(16.dp),
      elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        OutlinedTextField(
          value = email,
          onValueChange = {
            email = it
            errorMessage = null
          },
          label = { Text("이메일") },
          placeholder = { Text("member@kezlab.dev") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("login_email_input"),
        )

        OutlinedTextField(
          value = password,
          onValueChange = {
            password = it
            errorMessage = null
          },
          label = { Text("비밀번호") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("login_password_input"),
        )

        if (errorMessage != null) {
          Text(
            text = errorMessage.orEmpty(),
            color = CrimsonError,
            style = MaterialTheme.typography.bodySmall,
          )
        }

        Button(
          onClick = {
            onLogin(email, password).onFailure { err ->
              errorMessage = err.message ?: "로그인에 실패했습니다."
            }
          },
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("login_submit_button"),
        ) {
          Text("로그인", fontWeight = FontWeight.SemiBold)
        }
      }
    }

    Spacer(modifier = Modifier.height(16.dp))

    Text(
      text = "팁: 디버그 빌드에서는 AI 에이전트가 auth_auto_login MCP 툴로 이 화면을 우회할 수 있습니다.",
      style = MaterialTheme.typography.bodySmall,
      color = InkSecondary,
    )
  }
}
