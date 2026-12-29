package dtek.schedule

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlin.concurrent.thread

/** Push від сервера (Firebase Cloud Messaging). Коли застосунок закрито, сповіщення показує сама система
 *  (у повідомленні є notification), а сюди приходить лише відкритий застосунок і новий токен. */
class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { // виклик уже у фоновому потоці
        Store(this).token = token
        Checker.check(applicationContext) // підписує новий токен на адресу
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val n = message.notification ?: return
        val title = n.title ?: "ДТЕК"
        Notifier.show(this, Notifier.idFor(message.data["kind"]), title, n.body ?: "")
        if (Store(this).problem == null) Checker.check(applicationContext) // свіжі дані на екран і для нагадувань
    }

    companion object {
        /** Отримати токен (або видалити, якщо push вимкнено) і перевірити — так підписка на сервері стане актуальною. */
        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            val st = Store(app)
            val fm = runCatching { FirebaseMessaging.getInstance() }.getOrNull() ?: return
            if (!st.push) {
                if (st.token.isNotEmpty()) fm.deleteToken() // сервер сам прибере підписку, коли FCM скаже «токен недійсний»
                st.token = ""
                st.subscribedFor = ""
                return
            }
            fm.token.addOnSuccessListener { token ->
                if (token != st.token) {
                    st.token = token
                    thread { Checker.check(app) }
                }
            }
        }
    }
}
