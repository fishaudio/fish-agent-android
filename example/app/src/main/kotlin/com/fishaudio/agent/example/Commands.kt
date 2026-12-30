package com.fishaudio.agent.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/** One command of a scripted check: what to do, and the text that came with it. */
class Command(val name: String, val text: String?)

/**
 * The commands on their way to the main screen. They wait here while there
 * is no screen to take them: before it opens, and while the phone rotates.
 */
object Commands {
    private val waiting = Channel<Command>(Channel.UNLIMITED)

    val incoming: Flow<Command> = waiting.receiveAsFlow()

    fun send(command: Command) {
        waiting.trySend(command)
    }
}

/**
 * Takes the commands of scripted checks from `adb` (see the README):
 *
 *     adb shell am start -n com.fishaudio.agent.example/.CommandActivity --es cmd start
 *
 * A command can start a call and change where the app sends an API key, so
 * it must not come from another app on the phone. The manifest lets only a
 * sender that holds the DUMP permission start this Activity: the shell of
 * `adb` holds it, and an app cannot get it. The main screen, which any app
 * can start, reads nothing from the Intent that starts it.
 *
 * It shows nothing. It hands the command over, opens the main screen when no
 * screen of the app is open, and is gone. Only in builds made with automation
 * on (debug builds by default).
 */
class CommandActivity : Activity() {
    private var tookOne = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        take(intent)
    }

    // A command that comes while this one is on its way to the front waits
    // for it (singleTop in the manifest), and Android hands it over before
    // onResume.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    // An Activity that shows nothing has to finish before onResume returns.
    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        // Alone in its task: the app had no screen open.
        val opensTheApp = tookOne && isTaskRoot
        finish()
        // The main screen gets a task of its own. In this one it would stay
        // under this command's Intent, and Android would take every later
        // command for another start of the same task: it would bring the task
        // to the front and deliver nothing. Started after finish(), it does
        // not go to a task that is on its way out.
        if (opensTheApp) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun take(intent: Intent) {
        val name = intent.getStringExtra("cmd")
        if (!BuildConfig.AUTOMATION || name == null) return
        Commands.send(Command(name, intent.getStringExtra("text")))
        tookOne = true
    }
}
