import { describe, expect, it } from "vitest";
import {
  canRunOperationsRoles,
  canWriteRoles,
  decodeJwt,
  isExpiredClaims,
  isOwnerRoles,
  rolesFromClaims,
} from "./auth";

/** Builds an unsigned JWT string with the given claims (signature is never checked client-side). */
function fakeToken(claims: Record<string, unknown>): string {
  const encode = (value: unknown) =>
    Buffer.from(JSON.stringify(value))
      .toString("base64")
      .replace(/\+/g, "-")
      .replace(/\//g, "_")
      .replace(/=+$/, "");
  return `${encode({ alg: "RS256", typ: "JWT" })}.${encode(claims)}.sig`;
}

describe("decodeJwt", () => {
  it("decodes tenant, roles, subject and expiry", () => {
    const claims = decodeJwt(
      fakeToken({
        sub: "demo-owner",
        tenant_id: "demo-tenant",
        roles: ["OWNER"],
        exp: Math.floor(Date.now() / 1000) + 900,
      }),
    );
    expect(claims?.sub).toBe("demo-owner");
    expect(claims?.tenant_id).toBe("demo-tenant");
    expect(claims?.roles).toEqual(["OWNER"]);
  });

  it("returns null for malformed tokens", () => {
    expect(decodeJwt("not-a-jwt")).toBeNull();
    expect(decodeJwt("a.b")).toBeNull();
    expect(decodeJwt("a.!!!.c")).toBeNull();
  });
});

describe("role helpers (pure — no window/sessionStorage needed)", () => {
  it("maps roles to write permissions", () => {
    expect(rolesFromClaims(decodeJwt(fakeToken({ roles: ["READ_ONLY"] })))).toEqual(["READ_ONLY"]);
    expect(canWriteRoles(["READ_ONLY"])).toBe(false);
    expect(canRunOperationsRoles(["READ_ONLY"])).toBe(false);
    expect(isOwnerRoles(["READ_ONLY"])).toBe(false);

    expect(canWriteRoles(["MEMBER"])).toBe(false);
    expect(canRunOperationsRoles(["MEMBER"])).toBe(true);

    expect(canWriteRoles(["ADMIN"])).toBe(true);
    expect(canRunOperationsRoles(["ADMIN"])).toBe(true);

    expect(isOwnerRoles(["OWNER"])).toBe(true);
    expect(canWriteRoles(["OWNER"])).toBe(true);
  });

  it("treats missing roles as no permissions and expired tokens as expired", () => {
    const past = Math.floor(Date.now() / 1000) - 60;
    const future = Math.floor(Date.now() / 1000) + 900;
    expect(rolesFromClaims(decodeJwt(fakeToken({ sub: "u" })))).toEqual([]);
    expect(canWriteRoles(rolesFromClaims(decodeJwt(fakeToken({ sub: "u" }))))).toBe(false);
    expect(isExpiredClaims(decodeJwt(fakeToken({ exp: past })))).toBe(true);
    expect(isExpiredClaims(decodeJwt(fakeToken({ exp: future })))).toBe(false);
    expect(isExpiredClaims(null)).toBe(false);
    expect(isExpiredClaims(decodeJwt(fakeToken({ sub: "u" })))).toBe(false);
  });
});
