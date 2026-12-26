package my.kemudi.aa

/**
 * Decides which focus state the phone holds after each request it makes.
 *
 * The phone has one focus for everything. When Maps finishes talking it releases the focus it took for
 * that sentence, but music may still be playing underneath. Answering that release with LOSS takes the
 * sound away from the music too: it stops, and only comes back seconds later when Android Auto asks again.
 */
class AudioFocus {
    /** Music asked for the focus and has not given it back. */
    private var music = false
    /** Something short (Maps, a notification, the assistant) is talking over it. */
    private var brief = false

    /** Maps is talking and the music should be lowered. */
    var ducked = false
        private set

    fun request(type: Int, musicPlaying: Boolean): Int {
        ducked = type == MAY_DUCK
        return when (type) {
            GAIN -> { music = true; brief = false; STATE_GAIN }
            TRANSIENT -> { brief = true; STATE_GAIN_TRANSIENT }
            MAY_DUCK -> { brief = true; STATE_GUIDANCE_ONLY }
            else -> {
                // Only the first release after something brief goes back to the music. A second one is
                // the music itself ending, and must get LOSS or the phone keeps asking.
                val back = brief && (music || musicPlaying)
                brief = false
                music = back
                if (back) STATE_GAIN else STATE_LOSS
            }
        }
    }

    companion object {
        // requests
        const val GAIN = 1
        const val TRANSIENT = 2
        const val MAY_DUCK = 3
        const val RELEASE = 4

        // states
        const val STATE_GAIN = 1
        const val STATE_GAIN_TRANSIENT = 2
        const val STATE_LOSS = 3
        const val STATE_GUIDANCE_ONLY = 7
    }
}
