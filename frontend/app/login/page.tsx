"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { completeMfa, enrollMfa, login, verifyMfa } from "@/lib/auth";

/**
 * Sign-in (demo issuer). Username + password go to
 * `POST /auth/demo/login`; when the user has TOTP enrolled the API
 * answers `mfaRequired` and the second step completes it. Demo users
 * (passwords are the documented local-demo defaults — see
 * SECURITY.md): demo-owner (OWNER), demo-admin (ADMIN), demo-member
 * (MEMBER), demo-reader (READ_ONLY), all on tenant `demo-tenant`.
 * MFA setup below is for the signed-in user: enrol shows the secret
 * and otpauth URI once, then a code confirms it.
 */
export default function LoginPage() {
  const router = useRouter();
  const [username, setUsername] = useState("demo-owner");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [challengeToken, setChallengeToken] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [mfaEnrolled, setMfaEnrolled] = useState<boolean | null>(null);
  const [mfaSecret, setMfaSecret] = useState<{ secret: string; otpauthUri: string } | null>(null);
  const [mfaMessage, setMfaMessage] = useState<string | null>(null);

  async function signIn(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    const result = await login(username.trim(), password);
    if (!result.ok) {
      setError(result.error ?? "Sign-in failed.");
      return;
    }
    if (result.mfaRequired && result.challengeToken) {
      setChallengeToken(result.challengeToken);
      return;
    }
    router.push("/");
  }

  async function submitMfa(e: React.FormEvent) {
    e.preventDefault();
    if (!challengeToken) return;
    setError(null);
    const result = await completeMfa(challengeToken, code.trim());
    if (!result.ok) {
      setError(result.error ?? "Verification failed.");
      return;
    }
    router.push("/");
  }

  async function startEnrol() {
    setMfaMessage(null);
    const enrolled = await enrollMfa();
    if (!enrolled) {
      setMfaMessage("Could not start MFA enrolment — sign in first.");
      return;
    }
    setMfaSecret(enrolled);
  }

  async function confirmEnrol(e: React.FormEvent) {
    e.preventDefault();
    setMfaMessage(null);
    const ok = await verifyMfa(code.trim());
    setMfaMessage(
      ok
        ? "MFA enrolled. Sign-in will now ask for a code."
        : "That code did not match — try again.",
    );
    if (ok) setMfaEnrolled(true);
  }

  const demoUsers = [
    { user: "demo-owner", roles: "OWNER", password: "Demo-Owner-2026!" },
    { user: "demo-admin", roles: "ADMIN", password: "Demo-Admin-2026!" },
    { user: "demo-member", roles: "MEMBER", password: "Demo-Member-2026!" },
    { user: "demo-reader", roles: "READ_ONLY", password: "Demo-Reader-2026!" },
  ];

  return (
    <div className="mx-auto max-w-xl">
      <h1 className="text-2xl font-bold">Sign in</h1>
      <p className="mt-1 text-sm text-slate-400">
        Demo issuer (local only). The tenant and roles come from your user record, not from this
        form — you cannot sign in as a tenant or role you were not given.
      </p>

      {challengeToken ? (
        <form onSubmit={submitMfa} className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">Two-factor verification</h2>
          <p className="mt-1 text-sm text-slate-300">
            This account has TOTP enabled. Enter the 6-digit code from your authenticator app.
          </p>
          <label className="mt-3 block text-sm text-slate-300">
            Verification code
            <input
              value={code}
              onChange={(e) => setCode(e.target.value)}
              required
              inputMode="numeric"
              autoComplete="one-time-code"
              placeholder="123456"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 font-mono text-sm"
            />
          </label>
          <button
            type="submit"
            className="mt-3 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
          >
            Verify and sign in
          </button>
          {error ? (
            <p role="alert" className="mt-3 text-sm text-red-300">
              {error}
            </p>
          ) : null}
        </form>
      ) : (
        <form onSubmit={signIn} className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <label className="block text-sm text-slate-300">
            Username
            <input
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              required
              autoComplete="username"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            />
          </label>
          <label className="mt-3 block text-sm text-slate-300">
            Password
            <input
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              required
              autoComplete="current-password"
              placeholder="Demo password for this user"
              className="mt-1 w-full rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            />
          </label>
          <button
            type="submit"
            className="mt-3 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
          >
            Sign in
          </button>
          {error ? (
            <p role="alert" className="mt-3 text-sm text-red-300">
              {error}
            </p>
          ) : null}
        </form>
      )}

      <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm text-slate-300">
        <h2 className="font-semibold">Demo users (tenant demo-tenant)</h2>
        <ul className="mt-2 list-disc pl-5">
          {demoUsers.map((u) => (
            <li key={u.user}>
              <code>{u.user}</code> — {u.roles} — password <code>{u.password}</code>
            </li>
          ))}
        </ul>
        <p className="mt-2 text-xs text-slate-500">
          Local demo only. Change the passwords via the DEMO_PASSWORD_* environment variables;
          disable demo login entirely outside local use (see SECURITY.md).
        </p>
      </div>

      <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4 text-sm text-slate-300">
        <h2 className="font-semibold">MFA setup (TOTP)</h2>
        <p className="mt-1">
          {mfaEnrolled === null
            ? "Sign in first, then enrol here."
            : mfaEnrolled
              ? "MFA is enrolled for this account — sign-in asks for a code."
              : "MFA is not enrolled for this account."}
        </p>
        <button
          onClick={startEnrol}
          className="mt-3 rounded-md border border-slate-600 bg-slate-800 px-3 py-1.5 text-sm hover:bg-slate-700/60"
        >
          Enrol TOTP (show secret)
        </button>
        {mfaSecret ? (
          <div className="mt-3 rounded-lg border border-amber-800/60 bg-amber-950/50 p-3">
            <p className="font-mono text-xs break-all">Secret: {mfaSecret.secret}</p>
            <p className="mt-1 font-mono text-xs break-all">{mfaSecret.otpauthUri}</p>
            <p className="mt-1 text-xs">
              Scan the otpauth URI with an authenticator app (or type the secret in), then verify a
              code below. The secret is shown once.
            </p>
            <form onSubmit={confirmEnrol} className="mt-2 flex flex-wrap gap-2">
              <input
                value={code}
                onChange={(e) => setCode(e.target.value)}
                required
                inputMode="numeric"
                placeholder="123456"
                className="min-w-0 flex-1 rounded-md border border-slate-600 px-2 py-1.5 font-mono text-sm"
              />
              <button
                type="submit"
                className="rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700"
              >
                Verify and enrol
              </button>
            </form>
          </div>
        ) : null}
        {mfaMessage ? (
          <p role="status" className="mt-3 text-sm">
            {mfaMessage}
          </p>
        ) : null}
      </div>
    </div>
  );
}
