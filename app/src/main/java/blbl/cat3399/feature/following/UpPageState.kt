package blbl.cat3399.feature.following

/** Each UP tab owns a cursor. Keep the last successful page usable until a refresh commits. */
internal class UpPageState {
    class Request(val page: Int, val refresh: Boolean)

    var nextPage = 1
        private set
    var end = false
        private set
    private var active: Request? = null
    private var retry: Request? = null
    val loading get() = active != null
    val refreshing get() = active?.refresh == true
    val failed get() = retry != null
    val initial get() = nextPage == 1 && !loading && !failed

    fun begin(refresh: Boolean = false): Request? {
        if (refreshing || (!refresh && (loading || (end && !failed)))) return null
        val restart = refresh || retry?.refresh == true || nextPage == 1
        retry = null
        return Request(if (restart) 1 else nextPage, restart).also { active = it }
    }

    fun complete(request: Request, exhausted: Boolean): Boolean {
        if (active !== request) return false
        nextPage = request.page + 1
        end = exhausted
        active = null
        return true
    }

    fun fail(request: Request): Boolean {
        if (active !== request) return false
        active = null
        retry = request
        return true
    }
}
