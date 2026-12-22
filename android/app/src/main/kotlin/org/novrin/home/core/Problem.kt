package org.novrin.home.core

/** What can go wrong between this phone and a server, each with a text for people. Never holds a token, code or key. */
sealed class Problem(val text: String) : Exception(text, null, false, false) {
    data object OtherCertificate : Problem("This is not the server you paired with. Nothing was sent to it.")
    data object NotReached : Problem("The server does not answer. Is it on, and is this phone on the same network or VPN?")
    data object TokenRefused : Problem("The server no longer knows this phone. Pair again.")
    data object WrongCode : Problem("The code is not right.")
    data object CodeExpired : Problem("The code is too old or was already used. Make a new one on the server.")
    data object TooManyTries : Problem("Too many wrong tries. Make a new code on the server.")
    data object NotHomeNetwork : Problem("The server only answers on the home network or its VPN.")
    /** The other side did not prove that it knows the code. */
    data object NotProven : Problem("What answered does not know the code, so it may not be your server. Nothing was saved.")
    /** Something answered, but not in the way a Novrin Home server does. */
    data object BadAnswer : Problem("Something answered, but not like a Novrin Home server.")
    data object NewerServer : Problem("The server is newer than this app. Update Novrin Home on this phone.")
    /** The server says that something went wrong on its side, perhaps with its own words. */
    data class ServerTrouble(val words: String?) : Problem(if (words == null) "The server has a problem." else "The server has a problem: $words")
    /** What was asked about is not there (any more). */
    data object NotFound : Problem("The server does not know this any more.")
    data object BadAddress : Problem("This is not an address. It looks like 192.168.1.10 or server.local.")
    data object BadCode : Problem("A code has 10 letters and numbers, such as ABCDE-FGHJK.")
    data object BadLink : Problem("This is not a pairing link of a Novrin Home server.")
    data object Keystore : Problem("The Keystore of this phone did not let Novrin Home keep or read its key for this server.")
    data object NotSaved : Problem("The list of servers could not be saved on this phone.")
}
