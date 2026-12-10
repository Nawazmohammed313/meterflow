package com.meterflow.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The local demo issuer's signing key.
 *
 * <p>An ephemeral RSA-2048 keypair generated once per process start. It is never written to disk,
 * never committed, never logged, and a restart invalidates every token issued before it — which is
 * exactly the right failure mode for a demo key. Production must not use this class: wire a real
 * IdP via {@code app.auth.jwk-set-uri} and the resource server validates against the IdP's JWKS
 * instead (see {@link SecurityConfig}). The public key is published at {@code
 * /.well-known/jwks.json} so any JWT library can verify demo tokens without trusting this
 * codebase's word for it.
 */
@Component
public class DemoKeyService {

  private final RSAKey rsaKey;
  private final RSAPublicKey publicKey;

  public DemoKeyService() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      KeyPair pair = generator.generateKeyPair();
      this.publicKey = (RSAPublicKey) pair.getPublic();
      RSAPrivateKey privateKey = (RSAPrivateKey) pair.getPrivate();
      this.rsaKey =
          new RSAKey.Builder(publicKey)
              .privateKey(privateKey)
              .keyID(UUID.randomUUID().toString())
              .algorithm(JWSAlgorithm.RS256)
              .build();
    } catch (Exception e) {
      throw new IllegalStateException("failed to generate demo signing key", e);
    }
  }

  public RSAKey rsaKey() {
    return rsaKey;
  }

  public RSAPublicKey publicKey() {
    return publicKey;
  }

  public String keyId() {
    return rsaKey.getKeyID();
  }

  /** Public JWKS document (public key only — the private key never leaves this object). */
  public String jwksJson() {
    try {
      return "{\"keys\":[" + rsaKey.toPublicJWK().toJSONString() + "]}";
    } catch (Exception e) {
      throw new IllegalStateException("failed to serialise demo JWKS", e);
    }
  }
}
