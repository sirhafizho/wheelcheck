package com.wheelcheck.review

import jakarta.validation.Valid
import org.imgscalr.Scalr
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.*
import javax.imageio.ImageIO

@RestController
@RequestMapping("/api/reviews")
class ReviewController(
    private val reviewService: ReviewService,
    @Value("\${wheelcheck.uploads.dir:uploads}") private val uploadsDir: String
) {

    companion object {
        private val ALLOWED_CONTENT_TYPES = setOf("image/jpeg", "image/jpg", "image/png")
        private const val MAX_FILE_SIZE = 10L * 1024 * 1024 // 10MB
        private const val MAX_FILES_PER_REQUEST = 5
        private const val MAX_DIMENSION = 1200
        private const val MAX_SOURCE_DIMENSION = 6000
        private const val MAX_SOURCE_PIXELS = 25_000_000L
    }

    @GetMapping("/{id}")
    fun getReviewById(@PathVariable id: UUID): ResponseEntity<ReviewDto> {
        val review = reviewService.findById(id)
            ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(review)
    }

    @GetMapping("/place/{placeId}")
    fun getReviewsByPlace(@PathVariable placeId: UUID): ResponseEntity<List<ReviewDto>> {
        val reviews = reviewService.findByPlaceId(placeId)
        return ResponseEntity.ok(reviews)
    }

    @GetMapping("/user/{userId}")
    fun getReviewsByUser(@PathVariable userId: UUID): ResponseEntity<List<ReviewDto>> {
        val reviews = reviewService.findByUserId(userId)
        return ResponseEntity.ok(reviews)
    }

    @PostMapping
    fun createReview(
        @Valid @RequestBody request: CreateReviewRequest,
        authentication: Authentication?
    ): ResponseEntity<ReviewDto> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val review = reviewService.create(request, userId)
        return ResponseEntity.status(HttpStatus.CREATED).body(review)
    }

    @PutMapping("/{id}")
    fun updateReview(
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateReviewRequest,
        authentication: Authentication?
    ): ResponseEntity<ReviewDto> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val updated = reviewService.update(id, request, userId)
        return ResponseEntity.ok(updated)
    }

    @PostMapping("/{id}/photos")
    fun uploadPhotos(
        @PathVariable id: UUID,
        @RequestParam("files") files: List<MultipartFile>,
        authentication: Authentication?
    ): ResponseEntity<ReviewDto> {
        val userId = authentication?.principal as? UUID
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        // Verify ownership BEFORE reading files or writing to disk
        reviewService.assertReviewOwner(id, userId)

        if (files.size > MAX_FILES_PER_REQUEST) {
            throw IllegalArgumentException("Maximum $MAX_FILES_PER_REQUEST photos allowed per upload.")
        }

        val uploadPath = Paths.get(uploadsDir, "reviews", id.toString())
        Files.createDirectories(uploadPath)

        val urls = files.mapNotNull { file ->
            if (file.isEmpty) return@mapNotNull null

            if (file.contentType !in ALLOWED_CONTENT_TYPES) {
                throw IllegalArgumentException("Invalid image type: ${file.contentType}. Only JPEG and PNG are allowed.")
            }

            if (file.size > MAX_FILE_SIZE) {
                throw IllegalArgumentException("File too large. Maximum size is 10MB.")
            }

            val bytes = file.bytes
            if (!isValidImageContent(bytes)) {
                throw IllegalArgumentException("File content does not match a valid image format.")
            }

            assertSafeImageDimensions(bytes)

            // Re-encode through ImageIO to strip EXIF and sanitize content
            val image = ImageIO.read(ByteArrayInputStream(bytes))
                ?: throw IllegalArgumentException("Unable to read image file.")
            val processed = if (image.width > MAX_DIMENSION || image.height > MAX_DIMENSION) {
                Scalr.resize(image, Scalr.Method.QUALITY, Scalr.Mode.FIT_TO_WIDTH, MAX_DIMENSION, MAX_DIMENSION, Scalr.OP_ANTIALIAS)
            } else {
                image
            }

            val filename = "${UUID.randomUUID()}.jpg"
            val target = uploadPath.resolve(filename)
            ImageIO.write(processed, "jpg", target.toFile())
            "/uploads/reviews/$id/$filename"
        }

        val updated = reviewService.addPhotos(id, urls, userId)
        return ResponseEntity.ok(updated)
    }

    private fun assertSafeImageDimensions(bytes: ByteArray) {
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) {
                throw IllegalArgumentException("Unable to read image format.")
            }
            val reader = readers.next()
            try {
                reader.input = stream
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width <= 0 || height <= 0 ||
                    width > MAX_SOURCE_DIMENSION ||
                    height > MAX_SOURCE_DIMENSION ||
                    width.toLong() * height.toLong() > MAX_SOURCE_PIXELS
                ) {
                    throw IllegalArgumentException("Image dimensions exceed safe limits (max ${MAX_SOURCE_DIMENSION}px).")
                }
            } finally {
                reader.dispose()
            }
        }
    }

    private fun isValidImageContent(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return true
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return true
        return false
    }
}
