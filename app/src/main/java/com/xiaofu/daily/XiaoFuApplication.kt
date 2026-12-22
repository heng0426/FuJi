package com.xiaofu.daily

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import com.xiaofu.daily.data.RecordRepository
import com.xiaofu.daily.data.backup.BackupManager
import com.xiaofu.daily.data.local.XiaoFuDatabase
import com.xiaofu.daily.reminder.ReminderNotifier
import com.xiaofu.daily.reminder.ReminderScheduler
import com.xiaofu.daily.sync.SyncCoordinator
import com.xiaofu.daily.update.UpdateManager
import com.xiaofu.daily.update.UpdateNotifier
import com.xiaofu.daily.update.UpdateScheduler
import com.xiaofu.daily.widget.WidgetUpdater

/** 轻量服务定位器：单进程、单数据库实例，避免引入 DI 框架 */
object AppContainer {
    lateinit var repository: RecordRepository
        private set
    lateinit var backup: BackupManager
        private set
    lateinit var sync: SyncCoordinator
        private set

    fun init(context: Context) {
        val db = XiaoFuDatabase.build(context)
        val app = context.applicationContext
        repository = RecordRepository(db, app)
        backup = BackupManager(db, app)
        sync = SyncCoordinator(app, db)
        repository.onLocalChange = { sync.notifyLocalChange() }
    }
}

class XiaoFuApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContainer.init(this)
        UpdateManager.init(this)
        ReminderNotifier.ensureChannel(this)
        ReminderScheduler.schedule(this)
        UpdateNotifier.ensureChannel(this)
        UpdateScheduler.sync(this)
    }

    /**
     * 字体大小、深色模式等配置变化后立刻重绘小组件：
     * RemoteViews 里的字号是 sp，桌面重新应用时会跟随系统，但「紧凑/完整」的取舍需要重新渲染一次。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        WidgetUpdater.refreshAllAsync(this)
    }
}
