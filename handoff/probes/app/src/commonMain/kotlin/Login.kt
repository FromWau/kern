import com.fromwau.kern.logger.*
import com.fromwau.kern.result.*

data class User(val id: Long)
sealed interface LoginError : ResultError {
    data object WrongPassword : LoginError
    data class Locked(val phone: String) : LoginError, Personal { override fun masked() = copy(phone = "<phone>") }
    data class Server(val status: Int) : LoginError
}
val LoginError.logLevel get() = when (this) {
    LoginError.WrongPassword -> LogLevel.INFO
    is LoginError.Locked -> LogLevel.WARN
    is LoginError.Server -> LogLevel.ERROR
}
class LoginRepository(private val log: TaggedLogger, private val api: suspend (String) -> Result<User, LoginError>) {
    suspend fun login(phone: String): Result<User, LoginError> =
        api(phone).logError(log, "phone" to personal(phone), level = { it.logLevel }) { "login failed" }
}
