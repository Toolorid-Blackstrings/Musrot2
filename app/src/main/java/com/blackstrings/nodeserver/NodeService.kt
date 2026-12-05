    private fun downloadBitmap(urlStr: String): Bitmap? {
        return try {
            if (urlStr.startsWith("data:image")) {
                val base64Part = urlStr.substringAfter("base64,", "")
                if (base64Part.isNotEmpty()) {
                    val bytes = android.util.Base64.decode(base64Part, android.util.Base64.DEFAULT)
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
                return null
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        }
    }
