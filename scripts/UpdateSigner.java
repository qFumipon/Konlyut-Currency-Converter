import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import static java.util.Base64.*;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Offline release tooling. No secret in command-line arguments or file outputs. */
class UpdateSigner {
    static String record(Path file, String name) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(file), hash)) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest())+" "+Files.size(file)+" "+name+"\n";
    }
    public static void main(String[] args) throws Exception {
        if (args[0].equals("generate")) {
            if (System.console()!=null) throw new IllegalStateException("Use the provisioning script");
            var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            Files.writeString(Path.of(args[1]),getEncoder().encodeToString(pair.getPublic().getEncoded()), CREATE_NEW);
            System.out.print(getEncoder().encodeToString(pair.getPrivate().getEncoded()));
            return;
        }
        var dir = Path.of(args[1]);
        var version = args[2];
        var mode = args[0];
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IllegalArgumentException();
        var body = new StringBuilder("Konlyut/1 "+mode+" "+version+"\n");
        Path dest;
        if (mode.equals("release")) {
            dest=dir.resolve("Konlyut-Windows-v"+version+".update");
            for (var name: List.of("Konlyut-Windows-v"+version+".exe","Konlyut-Windows-Portable-v"+version+".zip"))
                body.append(record(dir.resolve(name),name));
            var index=Files.readAllLines(Path.of(args[4]).resolve("Konlyut.files"));
            if (!index.get(0).equals("Konlyut/1 installer "+version)) throw new IllegalArgumentException();
            for(String line:index.subList(1,index.size()-1)){
                var fields=line.split(" ",3);
                body.append(fields[0]+" "+fields[1]+" installed/"+fields[2]+"\n");
            }
        } else {
            if (!Set.of("portable","installer").contains(mode)) throw new IllegalArgumentException();
            dest=dir.resolve("Konlyut.files");
            try (var files=Files.walk(dir)) {
                for (var p:files.filter(Files::isRegularFile).sorted().toList())
                    body.append(record(p,dir.relativize(p).toString().replace('\\','/')));
            }
        }
        var keys=KeyFactory.getInstance("Ed25519");
        var sig=Signature.getInstance("Ed25519");
        var secret=getDecoder().decode(new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine());
        sig.initSign(keys.generatePrivate(new PKCS8EncodedKeySpec(secret)));
        Arrays.fill(secret,(byte)0);
        byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
        sig.update(bytes);
        var signed=sig.sign();
        sig.initVerify(keys.generatePublic(new X509EncodedKeySpec(getDecoder().decode(Files.readString(Path.of(args[3])).trim()))));
        sig.update(bytes);
        if (!sig.verify(signed)) throw new SignatureException("Wrong release key");
        Files.writeString(dest,body+getEncoder().encodeToString(signed)+"\n",CREATE_NEW);
    }
}
