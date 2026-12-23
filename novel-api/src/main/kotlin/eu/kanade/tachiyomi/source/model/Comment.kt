package eu.kanade.tachiyomi.source.model

/**
 * A comment, review or reply from an extension built without `:novel-api`, such as one of Keiyoushi's.
 *
 * Extensions construct it by this exact name and constructor, so neither can change on its own.
 */
class Comment(
    val id: String,
    val author: String,
    /** Markdown. */
    val body: String,
    val avatarUrl: String? = null,
    /** Epoch milliseconds, or 0 when the site does not say. */
    val postedAt: Long = 0,
    val likes: Long? = null,
    val dislikes: Long? = null,
    /** A review's score, from 0 to 100. */
    val rating: Int? = null,
    val replies: List<Comment> = emptyList(),
    /** Every reply on the site, including those not in [replies]. */
    val replyCount: Int = replies.size,
)
