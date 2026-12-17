package com.foodcam

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.util.Log

/**
 * 成片要写的拍照参数与地理位置。
 *
 * 系统相册里那张信息卡（时间 / 机型 / 12MP / ISO / 快门 / 光圈 / 焦距 / 位置）读的全是 JPEG 的
 * EXIF。我们的链路是「相机出 jpg → 解码 → 调色 → 重新压一张」，重新压缩会把原来那段 EXIF
 * 整个丢掉，所以以前相册里显示「无相机信息」「暂无地点信息」。
 *
 * 这里不猜数：ISO、快门、光圈、焦距都是拍这一张时 Camera2 真正回报的 `CaptureResult`，
 * 机型优先取厂商系统属性里的发售名（OPPO/一加/小米的 `Build.MODEL` 可能是入网型号），
 * 读不到再回退 `Build.MODEL`。拿不到的字段就不写，宁缺毋滥。
 */
object PhotoExif {

    /** Exif 规范里的 0x9011；android.media.ExifInterface 常量是 API 30 才有的，字符串本身没版本限制。 */
    private const val OFFSET_TIME_ORIGINAL = "OffsetTimeOriginal"

    /** 一张照片的拍摄参数快照，拍完那一刻取一次，之后只管往文件里写。 */
    data class Meta(
        val iso: Int?,
        val exposureNanos: Long?,
        val fNumber: Float?,
        val focalLengthMm: Float?,
        val focalLength35mm: Int?
    )

    fun manufacturer(): String = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }

    fun model(): String = DeviceNames.currentModel()

    /** 曝光时间写成 "1/90" 这种相册认的分数；>= 1 秒就写小数秒。 */
    private fun exposureText(nanos: Long): String {
        if (nanos <= 0) return ""
        val sec = nanos / 1_000_000_000.0
        return if (sec >= 1.0) {
            String.format(java.util.Locale.US, "%.1f", sec)
        } else {
            val denom = (1.0 / sec).toInt().coerceAtLeast(1)
            "1/$denom"
        }
    }

    /** 把参数写进相机刚出的那张临时 jpg（还没调色，是原始 EXIF 最全的时候）。 */
    fun tagCapture(
        path: String,
        meta: Meta,
        location: Location?,
        time: Long = System.currentTimeMillis()
    ) {
        runCatching {
            val exif = android.media.ExifInterface(path)
            exif.setAttribute(android.media.ExifInterface.TAG_MAKE, manufacturer())
            exif.setAttribute(android.media.ExifInterface.TAG_MODEL, model())
            exif.setAttribute(
                android.media.ExifInterface.TAG_SOFTWARE,
                "FoodCam"
            )
            val now = time
            val stamp = stampOf(now)
            exif.setAttribute(android.media.ExifInterface.TAG_DATETIME, stamp)
            exif.setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
            exif.setAttribute(android.media.ExifInterface.TAG_DATETIME_DIGITIZED, stamp)
            // 不带这个偏移量，OPPO 相册会把本地时间当 UTC 再加 8 小时，照片时间直接跳到第二天
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                exif.setAttribute(OFFSET_TIME_ORIGINAL, ExifTime.offsetText(now))
            }

            meta.iso?.let {
                exif.setAttribute(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS, it.toString())
                // 新系统相册读的是 ISO 这一个（TAG_ISO 是 API 29 才有的），两个都写才都认得
                exif.setAttribute(android.media.ExifInterface.TAG_ISO, it.toString())
            }
            meta.exposureNanos?.let {
                exif.setAttribute(
                    android.media.ExifInterface.TAG_EXPOSURE_TIME,
                    exposureText(it)
                )
            }
            meta.fNumber?.let {
                exif.setAttribute(android.media.ExifInterface.TAG_F_NUMBER, it.toString())
            }
            meta.focalLengthMm?.let {
                exif.setAttribute(android.media.ExifInterface.TAG_FOCAL_LENGTH, it.toString())
            }
            meta.focalLength35mm?.let {
                exif.setAttribute(
                    android.media.ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                    it.toString()
                )
            }
            if (location != null) {
                // android.media.ExifInterface 没有 setLatLong/setAltitude（那是 androidx 的），
                // 只能按度分秒写 TAG_GPS_*，跟下面 readSource 里的写法保持一致
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_LATITUDE,
                    gpsCoord(location.latitude, true)
                )
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_LATITUDE_REF,
                    if (location.latitude >= 0) "N" else "S"
                )
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_LONGITUDE,
                    gpsCoord(location.longitude, false)
                )
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_LONGITUDE_REF,
                    if (location.longitude >= 0) "E" else "W"
                )
                if (location.hasAltitude()) {
                    exif.setAttribute(
                        android.media.ExifInterface.TAG_GPS_ALTITUDE,
                        "${location.altitude}/1"
                    )
                    exif.setAttribute(
                        android.media.ExifInterface.TAG_GPS_ALTITUDE_REF,
                        if (location.altitude >= 0) "0" else "1"
                    )
                }
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_TIMESTAMP,
                    gpsTime(location.time)
                )
                exif.setAttribute(
                    android.media.ExifInterface.TAG_GPS_DATESTAMP,
                    gpsDate(location.time)
                )
            }
            exif.saveAttributes()
        }.onFailure { Log.w("PhotoExif", "tagCapture failed", it) }
    }

    /**
     * 读源图的拍摄时间。
     *
     * 存盘命名要用它而不是 System.currentTimeMillis()：「混乱时序」开启时拍摄时间会被
     * 丢到未来几天，文件名只有跟着 EXIF 走才不会和照片本身的时间打架。
     * 读不到（或老照片没写偏移量）时返回 null，由调用方回落到当前时间。
     */
    fun sourceTime(path: String?): Long? {
        if (path.isNullOrBlank()) return null
        return runCatching {
            val exif = android.media.ExifInterface(path)
            val stamp = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
                ?.takeIf { it.isNotBlank() }
                ?: exif.getAttribute(android.media.ExifInterface.TAG_DATETIME)?.takeIf { it.isNotBlank() }
                ?: return null
            ExifTime.parseMillis(stamp, exif.getAttribute(OFFSET_TIME_ORIGINAL))
        }.getOrNull()
    }

    /** 调完色写进临时 jpg 文件后再补 EXIF。用文件路径写：android.media.ExifInterface 对
     * FileDescriptor 调 saveAttributes() 在部分机型上会把 APP1 段写坏，导致相册/看图页解码失败，
     * 所以旧的 copyInto(FileDescriptor) 路径已经彻底删除，禁止再加回来。 */
    fun copyToFile(destPath: String, sourcePath: String?, location: Location?, stripPrivate: Boolean = false) {
        val values = readSource(sourcePath, location, stripPrivate)
        if (values.isEmpty()) return
        runCatching {
            val exif = android.media.ExifInterface(destPath)
            for ((tag, value) in values) exif.setAttribute(tag, value)
            exif.saveAttributes()
        }.onFailure { Log.w("PhotoExif", "copyToFile failed", it) }
    }

    /** 源文件的 EXIF，加上兜底值；这里是"能写什么"的唯一来源。 */
    private fun readSource(path: String?, location: Location?, stripPrivate: Boolean): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val src = if (path != null) {
            runCatching { android.media.ExifInterface(path) }.getOrNull()
        } else {
            null
        }

        val srcStamp = src?.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?.takeIf { it.isNotBlank() } ?: stampOf(System.currentTimeMillis())
        if (stripPrivate) {
            // 只留方向和拍摄时间；地点、机型、镜头/曝光参数全部不写。
            out[android.media.ExifInterface.TAG_ORIENTATION] =
                android.media.ExifInterface.ORIENTATION_NORMAL.toString()
            out[android.media.ExifInterface.TAG_DATETIME] = srcStamp
            out[android.media.ExifInterface.TAG_DATETIME_ORIGINAL] = srcStamp
            return out
        }

        fun copy(tag: String) {
            val v = src?.getAttribute(tag)
            if (!v.isNullOrBlank()) out[tag] = v
        }

        out[android.media.ExifInterface.TAG_ORIENTATION] =
            android.media.ExifInterface.ORIENTATION_NORMAL.toString()
        out[android.media.ExifInterface.TAG_MAKE] =
            src?.getAttribute(android.media.ExifInterface.TAG_MAKE)?.takeIf { it.isNotBlank() }
                ?: manufacturer()
        out[android.media.ExifInterface.TAG_MODEL] =
            src?.getAttribute(android.media.ExifInterface.TAG_MODEL)?.takeIf { it.isNotBlank() }
                ?: model()
        out[android.media.ExifInterface.TAG_SOFTWARE] = "FoodCam"

        copy(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS)
        copy(android.media.ExifInterface.TAG_ISO)
        copy(android.media.ExifInterface.TAG_EXPOSURE_TIME)
        copy(android.media.ExifInterface.TAG_F_NUMBER)
        copy(android.media.ExifInterface.TAG_APERTURE)
        copy(android.media.ExifInterface.TAG_FOCAL_LENGTH)
        copy(android.media.ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)
        copy(android.media.ExifInterface.TAG_FLASH)
        copy(android.media.ExifInterface.TAG_WHITE_BALANCE)
        copy(android.media.ExifInterface.TAG_EXPOSURE_BIAS_VALUE)
        copy(android.media.ExifInterface.TAG_SCENE_CAPTURE_TYPE)

        val stamp = src?.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?.takeIf { it.isNotBlank() } ?: stampOf(System.currentTimeMillis())
        out[android.media.ExifInterface.TAG_DATETIME] = stamp
        out[android.media.ExifInterface.TAG_DATETIME_ORIGINAL] = stamp
        // 源里带时区偏移就一起抄走；源没有（老照片、别的软件出的图）就不臆造
        copy(OFFSET_TIME_ORIGINAL)

        // 源里有 GPS 必须原样抄过去（以前只判断了 hasSourceGps 却没 copy，
        // 结果重新压缩后的成片把刚写进去的坐标整段丢了）；源里没有才用最近定位兜底
        copy(android.media.ExifInterface.TAG_GPS_LATITUDE)
        copy(android.media.ExifInterface.TAG_GPS_LATITUDE_REF)
        copy(android.media.ExifInterface.TAG_GPS_LONGITUDE)
        copy(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF)
        copy(android.media.ExifInterface.TAG_GPS_ALTITUDE)
        copy(android.media.ExifInterface.TAG_GPS_ALTITUDE_REF)
        copy(android.media.ExifInterface.TAG_GPS_TIMESTAMP)
        copy(android.media.ExifInterface.TAG_GPS_DATESTAMP)
        val hasSourceGps = !src?.getAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE)
            .isNullOrBlank()
        if (location != null && !hasSourceGps) {
            out[android.media.ExifInterface.TAG_GPS_LATITUDE] = gpsCoord(location.latitude, true)
            out[android.media.ExifInterface.TAG_GPS_LATITUDE_REF] = if (location.latitude >= 0) "N" else "S"
            out[android.media.ExifInterface.TAG_GPS_LONGITUDE] = gpsCoord(location.longitude, false)
            out[android.media.ExifInterface.TAG_GPS_LONGITUDE_REF] = if (location.longitude >= 0) "E" else "W"
            if (location.hasAltitude()) {
                out[android.media.ExifInterface.TAG_GPS_ALTITUDE] = "${location.altitude}/1"
                out[android.media.ExifInterface.TAG_GPS_ALTITUDE_REF] = if (location.altitude >= 0) "0" else "1"
            }
            out[android.media.ExifInterface.TAG_GPS_DATESTAMP] = gpsDate(location.time)
            out[android.media.ExifInterface.TAG_GPS_TIMESTAMP] = gpsTime(location.time)
        }
        return out
    }

    /** 度分秒格式（EXIF 只认这个）：52/1,31/1,1234/100 */
    private fun gpsCoord(value: Double, latitude: Boolean): String {
        val abs = kotlin.math.abs(value)
        val deg = abs.toInt()
        val minFloat = (abs - deg) * 60
        val min = minFloat.toInt()
        val sec = ((minFloat - min) * 60 * 100).toInt()
        return "$deg/1,$min/1,$sec/100"
    }

    private fun gpsDate(time: Long): String = ExifTime.utcDate(time)

    /** EXIF 的时间戳只有时分秒，日期在 TAG_GPS_DATESTAMP 里；两个都按规范写 UTC */
    private fun gpsTime(time: Long): String = ExifTime.utcTime(time)

    private fun stampOf(time: Long): String = ExifTime.localStamp(time)

    /**
     * 取一次定位：先看各 provider 的 lastKnown，都在 10 分钟以前就现等一次单次定位（最多 3 秒）。
     * 没有定位权限时直接返回 null —— 不写 GPS，相册显示"暂无地点信息"，总比写个假坐标强。
     */
    fun lastLocation(): Location? {
        val ctx = appContext ?: return null
        if (!Geo.hasPermission(ctx)) return null
        val manager = ctx.getSystemService(LocationManager::class.java) ?: return null
        val fresh = manager.allProviders
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .plus(listOfNotNull(lastFix))
            .maxByOrNull { it.time }
        if (fresh != null && System.currentTimeMillis() - fresh.time < 30 * 60_000L) {
            lastFix = fresh
            return fresh
        }
        // 没有可用定位：让监听器现在去要一次，下一张就能带上
        requestOnce(manager)
        return null
    }

    /** 持续监听定位回调，拿到的最新坐标放在 [lastFix]。 */
    @Volatile
    private var lastFix: Location? = null
    private var tracking = false
    private val listener = LocationListener { loc -> if (loc != null) lastFix = loc }

    /**
     * 启动或恢复拍摄页时调用：先收一次 lastKnown，再挂上持续定位监听并主动请求单次定位。
     * 只在有权限且 provider 可用时请求；失败静默，不影响拍照。
     */
    fun startLocationTracking(context: android.content.Context) {
        appContext = context.applicationContext
        if (!Geo.hasPermission(context)) return
        val manager = context.getSystemService(LocationManager::class.java) ?: return
        val newest = manager.allProviders
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        if (newest != null && (lastFix == null || newest.time > lastFix!!.time)) lastFix = newest
        if (tracking) {
            requestOnce(manager)
            return
        }
        tracking = true
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    manager.requestLocationUpdates(
                        provider, 15_000L, 5f, listener, android.os.Looper.getMainLooper()
                    )
                }
            }
        }
        requestOnce(manager)
    }

    private fun requestOnce(manager: LocationManager) {
        val ctx = appContext ?: return
        if (!Geo.hasPermission(ctx)) return
        // GPS 室内常常收不到星，先问网络定位；两条 provider 用各自 listener，
        // 共用同一个 listener 时后一次 requestSingleUpdate 会把前一次顶掉
        for (provider in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    val once = LocationListener { loc -> if (loc != null) lastFix = loc }
                    manager.requestSingleUpdate(provider, once, android.os.Looper.getMainLooper())
                }
            }
        }
    }

    /** 由 App 启动时注入，免得每个调用点都传 Context。 */
    var appContext: android.content.Context? = null
}

/** 定位权限与取点的小包装。 */
object Geo {
    fun hasPermission(context: android.content.Context): Boolean {
        val fine = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    val permissions = arrayOf(
        android.Manifest.permission.ACCESS_FINE_LOCATION,
        android.Manifest.permission.ACCESS_COARSE_LOCATION
    )
}