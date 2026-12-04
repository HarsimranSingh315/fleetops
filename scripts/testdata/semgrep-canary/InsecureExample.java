// DELIBERATELY INSECURE: scanner canary for SEC-09. Never compiled or shipped. See ../README.md.
package canary;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import javax.crypto.Cipher;

public class InsecureExample {

    public ResultSet findUser(Connection connection, String name) throws Exception {
        Statement statement = connection.createStatement();
        String query = "SELECT * FROM users WHERE name = '" + name + "'";
        return statement.executeQuery(query);
    }

    public byte[] weakHash(byte[] input) throws Exception {
        return MessageDigest.getInstance("MD5").digest(input);
    }

    public Cipher weakCipher() throws Exception {
        return Cipher.getInstance("DES/ECB/PKCS5Padding");
    }
}
