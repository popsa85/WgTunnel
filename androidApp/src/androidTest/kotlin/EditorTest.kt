package dev.awgproxy.app

import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.security.SecureRandom

class EditorTest {
    @Test fun saveMultilineProfile() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val ui = instrumentation.uiAutomation
        fun find(node: AccessibilityNodeInfo?, text: String?): AccessibilityNodeInfo? {
            node ?: return null
            if (if (text == null) node.isEditable else (node.text?.toString() == text || node.contentDescription?.toString() == text)) return node
            for (i in 0 until node.childCount) find(node.getChild(i), text)?.let { return it }
            return null
        }
        fun awaitNode(text: String?): AccessibilityNodeInfo {
            repeat(50) {
                Thread.sleep(100)
                find(ui.rootInActiveWindow, text)?.let { return it }
            }
            error("Missing editor control: $text")
        }
        fun click(text: String) {
            var node = awaitNode(text)
            while (!node.isClickable) node = checkNotNull(node.parent)
            check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        fun key() = Base64.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes), Base64.NO_WRAP)
        fun setField(value: String, index: Int) {
            val fields = mutableListOf<AccessibilityNodeInfo>()
            fun scan(node: AccessibilityNodeInfo?) {
                node ?: return
                if (node.isEditable) fields.add(node)
                for (i in 0 until node.childCount) scan(node.getChild(i))
            }
            awaitNode(null)
            scan(ui.rootInActiveWindow)
            check(fields[index].performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }))
        }
        val vault = Vault(activity)
        val before = vault.read()
        val title = "Test-" + System.nanoTime()
        try {
            click("Добавить туннель")
            click("Создать вручную")
            val config = """
                [Interface]
                PrivateKey = ${key()}
                Address = 10.77.0.2/32
                Jc = 2
                Jmin = 35
                Jmax = 48
                [Peer]
                PublicKey = ${key()}
                Endpoint = 127.0.0.1:51820
                AllowedIPs = 10.77.0.1/32
            """.trimIndent()
            setField(title, 0)
            setField(config, 1)
            click("Сохранить")
            awaitNode(title)
            click("Действия")
            awaitNode("Изменить")
            click("Удалить")
            click("Отмена")
            awaitNode(title)
            click("Добавить туннель")
            check(vault.read().current?.profile?.port == 51820)
            click("Создать вручную")
            setField(title + "-2", 0)
            setField(config.replace("51820", "51821").lines()
                .filterNot { it.trim().startsWith("J") }.joinToString("\n"), 1)
            click("Сохранить")
            awaitNode(title + "-2")
            check(vault.read().current?.profile?.port == 51821)
            check(vault.read().current?.kind == "WireGuard")
            click(title)
            awaitNode("Подключить")
            check(vault.read().current?.profile?.port == 51820)
            check(vault.read().current?.kind == "AmneziaWG")
            click("Маршрутизация")
            click("Только выбранные")
            awaitNode("Выбрать приложения")
            Session.running.value = true
            try {
                awaitNode("Сначала остановите туннель")
                var button = awaitNode("Выбрать приложения")
                while (button.isEnabled && !button.isClickable) button = checkNotNull(button.parent)
                check(!button.isEnabled)
            } finally {
                Session.running.value = false
            }
            awaitNode("Выбрано — 0")
            click("Выбрать приложения")
            awaitNode("Системные приложения")
            click("Системные приложения")
            setField(activity.packageName.dropLast(2), 0)
            click(activity.packageName)
            click("Сохранить выбор")
            awaitNode("Выбрано — 1")
            check(vault.read().included == setOf(activity.packageName))
            click("Все, кроме выбранных")
            awaitNode("Выбрано — 0")
            click("Выбрать приложения")
            setField(activity.packageName.dropLast(2), 0)
            click(activity.packageName)
            click("Сохранить выбор")
            awaitNode("Выбрано — 1")
            check(vault.read().excluded == setOf(activity.packageName))
        } finally {
            vault.write(before)
            Session.profile.value = before.current?.profile
            Session.routing = before
            activity.finish()
        }
    }
}
