package com.gesaracino.cithara.subsonic;

import com.gesaracino.cithara.subsonic.utils.StringUtil;

import java.security.SecureRandom;
import java.util.UUID;

public class SubsonicPreferences {
    private String serverUrl;
    private String username;
    private String clientName = "Cithara";
    private SubsonicAuthentication authentication;

    public String getServerUrl() {
        return serverUrl;
    }

    public String getUsername() {
        return username;
    }

    public String getClientName() {
        return clientName;
    }

    public SubsonicAuthentication getAuthentication() {
        return authentication;
    }

    public void setServerUrl(String serverUrl) {
        this.serverUrl = serverUrl;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    public void setAuthentication(String password, String token, String salt, boolean isLowSecurity) {
        if (password != null) {
            this.authentication = new SubsonicAuthentication(password, isLowSecurity);
        }

        if (token != null && salt != null) {
            this.authentication = new SubsonicAuthentication(token, salt);
            // The stored pair goes out in media URLs and in ping; the password stays in memory
            // only, to make a new pair for each API call (see SubsonicAuthentication.newPair).
            if (password != null && !isLowSecurity) {
                this.authentication.keepPasswordForNewPairs(password);
            }
        }
    }

    /** A token and the salt it was made with: the two parameters of one API call. */
    public static final class TokenPair {
        private final String token;
        private final String salt;

        private TokenPair(String token, String salt) {
            this.token = token;
            this.salt = salt;
        }

        public String getToken() {
            return token;
        }

        public String getSalt() {
            return salt;
        }
    }

    public static class SubsonicAuthentication {
        // 16 random hex characters: the specification asks for a salt of at least six.
        private static final int SALT_BYTES = 8;
        private static final SecureRandom RANDOM = new SecureRandom();

        private String password;
        private String salt;
        private String token;
        // The password of token mode. getPassword() never returns it: Subsonic.getParams() and
        // App.getSubsonicClient() read a non-null getPassword() as Legacy mode.
        private String passwordForNewPairs;

        public SubsonicAuthentication(String password, boolean isLowSecurity) {
            if (isLowSecurity) {
                this.password = password;
            } else {
                update(password);
            }
        }

        public SubsonicAuthentication(String token, String salt) {
            this.token = token;
            this.salt = salt;
        }

        void keepPasswordForNewPairs(String password) {
            this.passwordForNewPairs = password;
        }

        /**
         * A new salt and the token made from it, md5(password + salt), for one API call; null when
         * this authentication has no password in memory for token mode (Legacy mode, or a pair read
         * from the preferences with no password), so the caller keeps the stored pair.
         */
        public TokenPair newPair() {
            if (passwordForNewPairs == null) {
                return null;
            }
            byte[] bytes = new byte[SALT_BYTES];
            RANDOM.nextBytes(bytes);
            StringBuilder newSalt = new StringBuilder(SALT_BYTES * 2);
            for (byte b : bytes) {
                newSalt.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return new TokenPair(StringUtil.tokenize(passwordForNewPairs + newSalt), newSalt.toString());
        }

        public String getPassword() {
            return password;
        }

        public String getSalt() {
            return salt;
        }

        public String getToken() {
            return token;
        }

        void update(String password) {
            this.salt = UUID.randomUUID().toString();
            this.token = StringUtil.tokenize(password + salt);
            this.passwordForNewPairs = password;
        }
    }
}
