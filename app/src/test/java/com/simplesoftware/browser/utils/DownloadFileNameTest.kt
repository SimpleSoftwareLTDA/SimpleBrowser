package com.simplesoftware.browser.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadFileNameTest {
    private val oneDrive = "https://x.sharepoint.com/sites/a/_layouts/15/download.aspx?share=abc"

    private fun guess(url: String, contentDisposition: String? = null, mimeType: String? = null) =
        DownloadUtils.safeFileName(DownloadUtils.guessFileName(url, contentDisposition, mimeType))

    // Content-Disposition

    @Test
    fun quotedFileName() {
        assertEquals("Report.docx", guess(oneDrive, "attachment; filename=\"Report.docx\"", "application/octet-stream"))
    }

    @Test
    fun unquotedFileName() {
        assertEquals("plain.txt", guess("https://site.com/a", "ATTACHMENT;FILENAME=plain.txt", "text/plain"))
    }

    @Test
    fun utf8ExtendedFileNameAlone() {
        assertEquals("Report Q1.docx", guess(oneDrive, "attachment; filename*=UTF-8''Report%20Q1.docx", "application/octet-stream"))
    }

    @Test
    fun extendedFileNameWinsOverPlainOne() {
        assertEquals("Relatório.docx",
            guess(oneDrive, "attachment; filename=\"report.docx\"; filename*=UTF-8''Relat%C3%B3rio.docx"))
        assertEquals("Relatório.docx",
            guess(oneDrive, "attachment; filename*=UTF-8''Relat%C3%B3rio.docx; filename=\"report.docx\""))
    }

    @Test
    fun latin1ExtendedFileName() {
        assertEquals("vídeo.mp4", guess("https://site.com/a", "attachment; filename*=iso-8859-1''v%EDdeo.mp4", "video/mp4"))
    }

    @Test
    fun extendedFileNameWithLanguage() {
        assertEquals("€ rates.pdf", guess("https://site.com/a", "attachment; filename*=utf-8'en'%E2%82%AC%20rates.pdf"))
    }

    @Test
    fun continuedExtendedFileName() {
        assertEquals("long name.pdf", guess("https://site.com/a",
            "attachment; filename*0*=UTF-8''long%20; filename*1*=name.pdf"))
    }

    @Test
    fun fileNameAfterOtherParameters() {
        assertEquals("report.docx", guess(oneDrive, "attachment; size=10; filename=\"report.docx\""))
    }

    @Test
    fun fileNameWithoutDispositionType() {
        assertEquals("report.docx", guess(oneDrive, "filename=\"report.docx\""))
    }

    @Test
    fun semicolonInsideQuotedFileName() {
        assertEquals("a;b.pdf", guess("https://site.com/a", "attachment; filename=\"a;b.pdf\""))
    }

    @Test
    fun escapedQuoteInsideQuotedFileName() {
        assertEquals("ab.pdf", guess("https://site.com/a", "attachment; filename=\"a\\\"b.pdf\""))
    }

    @Test
    fun encodedWordFileName() {
        assertEquals("Relatório.pdf", guess("https://site.com/a", "attachment; filename=\"=?UTF-8?Q?Relat=C3=B3rio.pdf?=\""))
        assertEquals("Relatório.pdf", guess("https://site.com/a", "attachment; filename=\"=?utf-8?B?UmVsYXTDs3Jpby5wZGY=?=\""))
    }

    @Test
    fun malformedExtendedFileNameFallsBackToThePlainOne() {
        //one apostrophe only: not an RFC 5987 value, the plain filename is used
        assertEquals("good.pdf", guess("https://site.com/a", "attachment; filename=\"good.pdf\"; filename*=UTF-8'bad.pdf"))
    }

    @Test
    fun encodedWordWithLanguage() {
        //RFC 2231: =?charset*language?Q?...?=
        assertEquals("vídeo.mp4", guess("https://site.com/a", "attachment; filename=\"=?ISO-8859-1*en?Q?v=EDdeo.mp4?=\""))
    }

    @Test
    fun foldersInTheHeaderNameAreDropped() {
        assertEquals("passwd.bin", guess("https://site.com/a", "attachment; filename*=UTF-8''..%2F..%2Fetc%2Fpasswd"))
        assertEquals("x.apk", guess("https://site.com/a", "attachment; filename=\"../../x.apk\""))
    }

    @Test
    fun headerNameKeepsItsExtensionEvenIfTheTypeDiffers() {
        assertEquals("photo.jpg", guess("https://site.com/a", "attachment; filename=\"photo.jpg\"", "image/png"))
        assertEquals("data.csv", guess("https://site.com/a", "attachment; filename=\"data.csv\"", "application/octet-stream"))
    }

    @Test
    fun headerNameWithoutExtensionGetsTheOneOfTheType() {
        assertEquals("report.pdf", guess("https://site.com/a", "attachment; filename=\"report\"", "application/pdf"))
    }

    @Test
    fun unusableHeaderFallsBackToTheUrl() {
        assertEquals("video.mp4", guess("https://site.com/video.mp4", "attachment"))
        assertEquals("video.mp4", guess("https://site.com/video.mp4", "attachment; filename=\"\""))
        assertNull(DownloadUtils.contentDispositionFileName("inline"))
    }

    // URL and MIME type

    @Test
    fun trailingDotDoesNotMakeADoubleDot() {
        assertEquals("report.pdf", guess("https://site.com/a", "attachment; filename=\"report.\"", "application/pdf"))
    }

    @Test
    fun upperCaseTypeGivesItsExtension() {
        assertEquals("report.pdf", guess("https://site.com/report", "attachment; filename=\"report\"", "Application/PDF"))
        assertEquals("get.pdf", guess("https://site.com/get.php", null, "Application/PDF"))
    }

    @Test
    fun urlNameIsUsedWithoutHeader() {
        assertEquals("video.mp4", guess("https://site.com/files/video.mp4?token=1"))
        assertEquals("relatório.pdf", guess("https://site.com/files/relat%C3%B3rio.pdf"))
    }

    @Test
    fun handlerExtensionOfTheUrlIsReplacedByTheOneOfTheType() {
        val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        assertEquals("download.docx", guess(oneDrive, null, docx))
        assertEquals("download.docx", guess(oneDrive, null, "$docx; charset=binary"))
        assertEquals("get.zip", guess("https://site.com/get.php?id=3", null, "application/zip"))
    }

    @Test
    fun handlerExtensionStaysWhenTheTypeTellsNothing() {
        assertEquals("download.aspx", guess(oneDrive, null, "application/octet-stream"))
        assertEquals("download.aspx", guess(oneDrive, null, null))
    }

    @Test
    fun urlExtensionIsKeptWhenTheTypeDiffers() {
        assertEquals("file.pdf", guess("https://site.com/file.pdf", null, "application/octet-stream"))
        assertEquals("file.pdf", guess("https://site.com/file.pdf", null, "text/html"))
        assertEquals("archive.tar.gz", guess("https://site.com/archive.tar.gz", null, "application/x-tar"))
        assertEquals("my.file.name.pdf", guess("https://site.com/my.file.name.pdf", null, "application/pdf"))
    }

    @Test
    fun nameWithoutExtensionGetsTheOneOfTheType() {
        assertEquals("download.pdf", guess("https://site.com/download", null, "application/pdf"))
        assertEquals("download.html", guess("https://site.com/download", null, "text/html"))
        assertEquals("download.txt", guess("https://site.com/download", null, "text/plain"))
        assertEquals("download.bin", guess("https://site.com/download", null, "application/octet-stream"))
        assertEquals("download.bin", guess("https://site.com/download", null, null))
        assertEquals("downloadfile.bin", guess("https://site.com/", null, null))
    }

    @Test
    fun encodedSlashStaysInTheUrlName() {
        //the segment is decoded after it is taken, and the folder part is dropped by safeFileName
        assertEquals("b.pdf", guess("https://site.com/files/a%2Fb.pdf"))
    }

    // Unique names

    private fun taken(vararg names: String): (String) -> Boolean {
        val set = names.map { it.lowercase() }.toSet()
        return { it.lowercase() in set }
    }

    @Test
    fun freeNameIsKept() {
        assertEquals("report.pdf", DownloadUtils.uniqueFileName("report.pdf", taken("other.pdf")))
    }

    @Test
    fun takenNameGetsANumber() {
        assertEquals("report (1).pdf", DownloadUtils.uniqueFileName("report.pdf", taken("report.pdf")))
        assertEquals("report (3).pdf", DownloadUtils.uniqueFileName("report.pdf", taken("report.pdf", "report (1).pdf", "report (2).pdf")))
    }

    @Test
    fun numberGoesBeforeTheLastExtension() {
        assertEquals("archive.tar (1).gz", DownloadUtils.uniqueFileName("archive.tar.gz", taken("archive.tar.gz")))
    }

    @Test
    fun nameWithoutExtensionGetsTheNumberAtTheEnd() {
        assertEquals("README (1)", DownloadUtils.uniqueFileName("README", taken("README")))
        assertEquals(".config (1)", DownloadUtils.uniqueFileName(".config", taken(".config")))
    }

    @Test
    fun collisionIgnoresCase() {
        assertEquals("Report (1).PDF", DownloadUtils.uniqueFileName("Report.PDF", taken("report.pdf")))
    }

    @Test
    fun apkMimeTypeAppendsApkExtensionWhenMissing() {
        val apkMime = "application/vnd.android.package-archive"
        assertEquals("invoice.pdf.apk", guess("https://site.com/a", "attachment; filename=\"invoice.pdf\"", apkMime))
        assertEquals("invoice.pdf.apk", guess("https://site.com/invoice.pdf", null, "$apkMime; charset=utf-8"))
        assertEquals("app.apk", guess("https://site.com/app", null, apkMime))
        assertEquals("app.apk", guess("https://site.com/app.apk", null, apkMime))
        assertEquals("app.APK", DownloadUtils.ensureApkExtension("app.APK", apkMime))
        assertEquals("photo.jpg", DownloadUtils.ensureApkExtension("photo.jpg", "image/jpeg"))
    }
}
