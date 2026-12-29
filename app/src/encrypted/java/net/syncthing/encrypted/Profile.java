package net.syncthing.encrypted;

import static java.nio.charset.StandardCharsets.UTF_8;

import android.security.keystore.*;
import java.io.*;
import java.nio.file.Files;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.xml.parsers.*;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.*;

// Keep the provisioned profile immutable. Only the disposable engine copy changes mode.
final class Profile {
  String api, peer, device;

  private static byte[] decrypt(byte[] bytes, java.security.Key key) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, bytes, 0, 12));
    return c.doFinal(bytes, 12, bytes.length - 12);
  }

  private static java.security.Key profileKey() throws Exception {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    return store.getKey("sample.profile", null);
  }

  static String seal(File home, String id, String password) throws Exception {
    new Profile().config(home);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, profileKey());
    cipher.updateAAD(id.getBytes(UTF_8));
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(cipher.getIV());
    out.write(cipher.doFinal(password.getBytes(UTF_8)));
    return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
  }

  private String open(SyncPlan plan) throws Exception {
    byte[] data = android.util.Base64.decode(plan.secret, android.util.Base64.NO_WRAP);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, profileKey(), new GCMParameterSpec(128, data, 0, 12));
    cipher.updateAAD(plan.id.getBytes(UTF_8));
    return new String(cipher.doFinal(data, 12, data.length - 12), UTF_8);
  }

  private byte[] config(File home) throws Exception {
    File source = new File(home, "config.xml"), sealed = new File(home, "profile.gcm");
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    String alias = "sample.profile";
    if (!ks.containsAlias(alias) && !sealed.exists()) {
      KeyGenerator kg = KeyGenerator.getInstance("AES", "AndroidKeyStore");
      kg.init(
          new KeyGenParameterSpec.Builder(
                  alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
              .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
              .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
              .build());
      kg.generateKey();
    }
    java.security.Key key = ks.getKey(alias, null);
    if (!sealed.exists()) {
      byte[] original = Files.readAllBytes(source.toPath());
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, key);
      File tmp = new File(home, "profile.tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(c.getIV());
        out.write(c.doFinal(original));
        out.getFD().sync();
      }
      if (!java.util.Arrays.equals(original, decrypt(Files.readAllBytes(tmp.toPath()), key))
          || !tmp.renameTo(sealed)) throw new IOException();
    }
    byte[] bytes = decrypt(Files.readAllBytes(sealed.toPath()), key);
    Files.deleteIfExists(source.toPath());
    return bytes;
  }

  String localID(File home) throws Exception {
    Document doc =
        DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(config(home)));
    Element folder = (Element) doc.getElementsByTagName("folder").item(0);
    NodeList nodes = folder.getElementsByTagName("device");
    for (int i = 0; i < nodes.getLength(); i++) {
      Element dev = (Element) nodes.item(i);
      Node pw = dev.getElementsByTagName("encryptionPassword").item(0);
      if (pw == null || pw.getTextContent().isEmpty()) return dev.getAttribute("id");
    }
    throw new IOException("No local device");
  }

  void prepare(File home, File runtime, File root, String mode, boolean persistent, SyncPlan plan)
      throws Exception {
    runtime.mkdirs();
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(config(home)));
    Element folder = (Element) doc.getElementsByTagName("folder").item(0);
    if (!"sample".equals(folder.getAttribute("id"))
        || !"receiveonly".equals(folder.getAttribute("type")))
      throw new IOException("Unexpected profile");
    NodeList peers = folder.getElementsByTagName("device");
    if (peers.getLength() != 2) throw new IOException("Unexpected peers");
    for (int i = 0; i < 2; i++) {
      Element dev = (Element) peers.item(i);
      Node pw = dev.getElementsByTagName("encryptionPassword").item(0);
      if (pw != null && !pw.getTextContent().isEmpty()) {
        peer = dev.getAttribute("id");
        if (!plan.secret.isEmpty()) pw.setTextContent(open(plan));
        else if (!SyncPlan.ORIGINAL.equals(plan.id))
          throw new IOException("Missing folder password");
      } else device = dev.getAttribute("id");
    }
    if (peer == null || device == null) throw new IOException("Encryption required");
    folder.setAttribute("id", plan.id);
    folder.setAttribute("label", plan.label);
    folder.setAttribute("path", root.toString());
    folder.setAttribute("type", mode);
    if (persistent) {
      folder.setAttribute("rescanIntervalS", "30");
      folder.setAttribute("fsWatcherEnabled", "true");
      folder.setAttribute("ignorePerms", "true");
    }
    api = doc.getElementsByTagName("apikey").item(0).getTextContent();
    Element gui = (Element) doc.getElementsByTagName("gui").item(0);
    gui.getElementsByTagName("address").item(0).setTextContent(home + "/gui.sock");
    for (String name : new String[] {"cert.pem", "key.pem"})
      Files.copy(new File(home, name).toPath(), new File(runtime, name).toPath());
    TransformerFactory.newInstance()
        .newTransformer()
        .transform(new DOMSource(doc), new StreamResult(new File(runtime, "config.xml")));
  }
}
