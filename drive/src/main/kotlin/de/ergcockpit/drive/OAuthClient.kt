package de.ergcockpit.drive

import de.ergcockpit.dyn.Dyn

/** Google-OAuth-Client vom Typ „Desktop-App“. Das Secret gehört in den sicheren Speicher der App. */
data class OAuthClient(val clientId: String, val clientSecret: String) {
    override fun toString() = "OAuthClient(clientId=$clientId, clientSecret=***)"

    companion object {
        private const val CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"

        /**
         * Übernimmt Client-ID und Secret einzeln oder eine komplette client_secrets.json im ersten
         * Feld (erkannt am führenden "{"). Die Fehlermeldungen nennen, was konkret fehlt.
         */
        fun fromInput(input: String, clientSecret: String? = null): OAuthClient {
            val text = input.trim()
            if (text.isEmpty()) throw DriveException("Bitte die Client-ID eintragen.")

            val id: String
            val secret: String
            if (text.startsWith("{")) {
                // Keine Parser-Meldung weitergeben: sie kann einen Ausschnitt mit dem Secret enthalten.
                val root = parseObject(text)
                    ?: throw DriveException("Das sieht nach JSON aus, ist aber keines.")
                val section = Dyn.obj(root["installed"])?.takeIf { it.isNotEmpty() }
                    ?: Dyn.obj(root["web"])
                    ?: emptyMap()
                id = (section["client_id"] as? String).orEmpty().trim()
                secret = (section["client_secret"] as? String).orEmpty().trim()
            } else {
                id = text
                secret = clientSecret.orEmpty().trim()
            }

            if (id.isEmpty()) throw DriveException("Es fehlt die Client-ID.")
            if (!id.endsWith(CLIENT_ID_SUFFIX)) {
                throw DriveException(
                    "Die Client-ID sieht nicht wie eine Google-Client-ID aus — sie endet " +
                        "normalerweise auf '.apps.googleusercontent.com'."
                )
            }
            if (secret.isEmpty()) {
                throw DriveException(
                    "Es fehlt das Client-Secret. Bei einer OAuth-Client-ID vom Typ 'Desktop-App' " +
                        "steht es in der Cloud Console direkt neben der ID."
                )
            }
            return OAuthClient(id, secret)
        }
    }
}
