package com.example.bilitranscript

import android.content.Context
import com.example.bilitranscript.data.db.AppDatabase
import com.example.bilitranscript.data.db.LogSink

/**
 * 极简依赖容器（手写 Service Locator）。
 * 让 Compose 界面、ViewModel、前台下载服务与悬浮球 Service 共用同一批单例，
 * 避免引入 Hilt/Koin。所有获取方法均使用 applicationContext，安全防泄漏。
 */
object AppGraph {

    @Volatile private var settingsRepo: SettingsRepository? = null
    @Volatile private var historyRepo: HistoryRepository? = null
    @Volatile private var recognizer: SpeechRecognizer? = null
    @Volatile private var separator: VocalSeparator? = null
    @Volatile private var vadSegmenter: VadSegmenter? = null
    @Volatile private var modelManager: ModelManager? = null
    @Volatile private var engineRegistry: InferenceEngineRegistry? = null
    @Volatile private var benchmarkStore: BenchmarkStore? = null
    @Volatile private var radarFetcher: AsrRadarFetcher? = null
    @Volatile private var database: AppDatabase? = null

    fun init(context: Context) {
        val app = context.applicationContext
        database = AppDatabase.get(app)
        LogSink.bind(database!!)
    }

    fun database(context: Context): AppDatabase =
        database ?: synchronized(this) {
            database ?: AppDatabase.get(context.applicationContext).also { database = it }
        }

    fun settings(context: Context): SettingsRepository =
        settingsRepo ?: synchronized(this) {
            settingsRepo ?: SettingsRepository(context.applicationContext).also { settingsRepo = it }
        }

    fun history(context: Context): HistoryRepository =
        historyRepo ?: synchronized(this) {
            historyRepo ?: HistoryRepository(context.applicationContext).also { historyRepo = it }
        }

    fun models(context: Context): ModelManager =
        modelManager ?: synchronized(this) {
            modelManager ?: ModelManager(context.applicationContext).also { modelManager = it }
        }

    fun engines(context: Context): InferenceEngineRegistry =
        engineRegistry ?: synchronized(this) {
            engineRegistry ?: InferenceEngineRegistry(context.applicationContext).also { engineRegistry = it }
        }

    fun benchmarks(context: Context): BenchmarkStore =
        benchmarkStore ?: synchronized(this) {
            benchmarkStore ?: BenchmarkStore(context.applicationContext).also { benchmarkStore = it }
        }

    fun radar(context: Context): AsrRadarFetcher =
        radarFetcher ?: synchronized(this) {
            radarFetcher ?: AsrRadarFetcher(context.applicationContext).also { radarFetcher = it }
        }

    fun vad(context: Context): VadSegmenter =
        vadSegmenter ?: synchronized(this) {
            vadSegmenter ?: VadSegmenter(context.applicationContext).also { vadSegmenter = it }
        }

    /** 识别器是重对象（要加载模型），全进程单例，按设置惰性重配置。 */
    fun recognizer(context: Context): SpeechRecognizer =
        recognizer ?: synchronized(this) {
            recognizer ?: SpeechRecognizer(
                context = context.applicationContext,
                modelManager = models(context),
                engineRegistry = engines(context)
            ).also { recognizer = it }
        }

    fun separator(context: Context): VocalSeparator =
        separator ?: synchronized(this) {
            separator ?: VocalSeparator(context.applicationContext).also { separator = it }
        }

    /** 每次提取新建一个管线（轻对象），复用上面的单例。 */
    fun pipeline(context: Context): TranscriptionPipeline {
        val app = context.applicationContext
        return TranscriptionPipeline(
            context = app,
            downloader = BiliDownloader(),
            recognizer = recognizer(app),
            separator = separator(app),
            settingsRepo = settings(app)
        )
    }
}
