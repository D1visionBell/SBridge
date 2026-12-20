package app.sbridge.receiver

/** Keep only the current immutable source lists. Local filters and unread state are evaluated at render time. */
internal class InboxThreads(private val normalize: (String, String) -> String = ::conversationKey) {
    private var lastMessages: List<ReceivedSms>? = null
    private var lastAttempts: List<SmsAttempt>? = null
    private var lastCountry = ""
    private var grouped: Map<String, List<ReceivedSms>> = emptyMap()

    fun group(messages: List<ReceivedSms>, attempts: List<SmsAttempt>, country: String): Map<String, List<ReceivedSms>> {
        if (messages === lastMessages && attempts === lastAttempts && country == lastCountry) return grouped
        val keys = hashMapOf<String, String>()
        grouped = visibleMessages(messages, attempts).groupBy { sms ->
            keys.getOrPut(sms.address) { normalize(sms.address, country) }
        }
        lastMessages = messages
        lastAttempts = attempts
        lastCountry = country
        return grouped
    }
}

/** Messages from [messages] plus unsynced send attempts, newest first. */
internal fun visibleMessages(messages: List<ReceivedSms>, attempts: List<SmsAttempt>): List<ReceivedSms> =
    if (attempts.isEmpty()) messages else
        (messages + attempts.filter { it.syncedID == null }.map { it.sms }).sortedByDescending { it.date }

/**
 * Caches one conversation's messages so that state changes unrelated to messages (pings, battery,
 * call status…) do not repeat phone-number normalization for every stored message.
 */
internal class ConversationThreadIndex(
    private val keyOf: (address: String, country: String) -> String = ::conversationKey
) {
    class Thread(
        /** Visible messages without reaction messages, newest first. */
        val messages: List<ReceivedSms>,
        val storedIDs: Set<String>,
        val incomingIDs: Set<String>,
        val reactions: Map<String, List<SmsReaction>>
    )

    private val keys = HashMap<String, String>()
    private var keysCountry: String? = null
    private var lastMessages: List<ReceivedSms>? = null
    private var lastAttempts: List<SmsAttempt>? = null
    private var lastCountry: String? = null
    private var lastKey: String? = null
    private var lastPinned: String? = null
    private var cached: Thread? = null

    /** Number of times [thread] had to rebuild the conversation. */
    var rebuilds = 0
        private set

    fun key(address: String, country: String): String {
        if (keysCountry != country) {
            keys.clear()
            keysCountry = country
        }
        return keys.getOrPut(address) { keyOf(address, country) }
    }

    /**
     * Returns the thread for [key]. The result is reused while the message and attempt lists are the
     * same instances; [pinned] keeps a linked reaction message visible as a normal bubble.
     */
    fun thread(messages: List<ReceivedSms>, attempts: List<SmsAttempt>, country: String, key: String?, pinned: String?): Thread {
        cached?.let {
            if (messages === lastMessages && attempts === lastAttempts && country == lastCountry &&
                key == lastKey && pinned == lastPinned) return it
        }
        rebuilds++
        val stored = if (key == null) emptyList() else messages.filter { key(it.address, country) == key }
        val storedIDs = stored.mapTo(HashSet()) { it.id }
        val incomingIDs = stored.asSequence().filter { it.direction == "in" }.mapTo(HashSet()) { it.id }
        val thread = if (key == null) emptyList() else if (attempts.isEmpty()) stored
            else visibleMessages(messages, attempts).filter { key(it.address, country) == key }
        val latestByBody = mutableMapOf<String, String>()
        val reactions = mutableMapOf<String, MutableMap<String, SmsReaction>>()
        val reactionIDs = mutableSetOf<String>()
        for (sms in thread.asReversed()) {
            val parsed = SmsReaction.parse(sms.body)
            val targetID = parsed?.let { latestByBody[it.second] }
            if (parsed != null && targetID != null && sms.id != pinned && sms.id in storedIDs) {
                reactions.getOrPut(targetID) { mutableMapOf() }[sms.direction] = parsed.first
                reactionIDs.add(sms.id)
            } else latestByBody[sms.body] = sms.id
        }
        return Thread(thread.filterNot { it.id in reactionIDs }, storedIDs, incomingIDs,
            reactions.mapValues { it.value.values.toList() }).also {
            cached = it
            lastMessages = messages
            lastAttempts = attempts
            lastCountry = country
            lastKey = key
            lastPinned = pinned
        }
    }
}
