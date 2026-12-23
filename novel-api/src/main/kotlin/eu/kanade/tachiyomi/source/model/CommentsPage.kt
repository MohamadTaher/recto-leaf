package eu.kanade.tachiyomi.source.model

/** A page of [Comment]s. [nextPage] asks for the next one, and is null on the last. */
class CommentsPage(val comments: List<Comment>, val nextPage: String?)
