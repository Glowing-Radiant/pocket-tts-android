package dev.pockettts.android.data

/** Texts of the Speak tab. */
object SpeakText {
    class Example(val title: String, val text: String)

    private val english = listOf(
        Example("Notification", "Notification from Messages: Are we still on for dinner at 7:30? Double tap to reply."),
        Example("Story", "Once upon a time, in a village at the edge of a great forest, there lived a clockmaker who could hear time itself."),
        Example("News", "Breaking news: scientists confirm that cats do, in fact, understand every word you say. They simply choose not to respond."),
        Example("Pangram", "The quick brown fox jumps over the lazy dog. Then it takes a well-deserved nap."),
    )

    /** Things to try, in the language of the model. */
    fun examples(bundle: String): List<Example> = listOf(Example("Greeting", Catalog.sampleText(bundle))) +
        if (Catalog.bundle(bundle)?.locale?.language == "en") english else listOf(Example("Everyday speech", Catalog.referenceText(bundle)))

    /** A file name, without extension, that tells what is said in it: the first words of [text]. */
    fun audioName(text: String): String {
        val name = StringBuilder()
        for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }.map(::fileName)) {
            if (name.isNotEmpty() && name.length + word.length > 40) break
            if (name.isNotEmpty()) name.append(' ')
            name.append(word)
        }
        // Not in the middle of a letter written with two chars.
        var end = minOf(name.length, 60)
        if (end in 1 until name.length && name[end - 1].isHighSurrogate()) end--
        return name.substring(0, end).trim { it == '.' || it == '_' || it == ',' || it == ' ' }.ifEmpty { "Pocket TTS" }
    }

    /** [name] as a file name: letters of every script stay, only what file systems refuse goes. */
    fun fileName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
}
