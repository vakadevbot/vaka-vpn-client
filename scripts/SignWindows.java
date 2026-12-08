import java.nio.file.*;
import java.security.*;
import java.util.Arrays;

class SignWindows {
    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("SIGNING_PASSWORD").toCharArray();
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(Path.of(args[0]))) { store.load(input, password); }
        var key = (PrivateKey) store.getKey("panel", password);
        Arrays.fill(password, '\0');
        var sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(key);
        sig.update(Files.readAllBytes(Path.of(args[1])));
        Files.write(Path.of(args[2]), sig.sign());
    }
}
