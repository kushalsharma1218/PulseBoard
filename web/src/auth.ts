import { OidcClient, UserManager, WebStorageStateStore, type User, type UserManagerSettings } from 'oidc-client-ts';
import { getConfig } from './config';

let manager: UserManager | null = null;

function settings(): UserManagerSettings {
  const { oidcAuthority, clientId } = getConfig();
  const origin = window.location.origin;
  return {
    authority: oidcAuthority,
    client_id: clientId,
    redirect_uri: `${origin}/app/callback`,
    post_logout_redirect_uri: `${origin}/app/`,
    response_type: 'code',
    scope: 'openid profile email',
    automaticSilentRenew: true,
    userStore: new WebStorageStateStore({ store: window.sessionStorage }),
  };
}

function userManager(): UserManager {
  manager ??= new UserManager(settings());
  return manager;
}

export async function currentUser(): Promise<User | null> {
  const user = await userManager().getUser();
  return user && !user.expired ? user : null;
}

export function signIn(returnTo = window.location.pathname): Promise<void> {
  return userManager().signinRedirect({ state: { returnTo } });
}

/**
 * Opens Keycloak's registration form. It is the same PKCE request as signing in, sent to Keycloak's
 * registrations endpoint, so a new user comes back already signed in.
 */
export async function signUp(): Promise<void> {
  const request = await new OidcClient(settings()).createSigninRequest({ state: { returnTo: '/app' } });
  window.location.assign(request.url.replace('/protocol/openid-connect/auth?', '/protocol/openid-connect/registrations?'));
}

let finishing: Promise<string> | null = null;

/** Completes the redirect back from Keycloak. Safe to call twice; the code is only exchanged once. */
export function finishSignIn(): Promise<string> {
  finishing ??= userManager().signinRedirectCallback().then((user) => {
    const state = user.state as { returnTo?: string } | undefined;
    const target = state?.returnTo ?? '/app';
    return target.startsWith('/app') && !target.startsWith('/app/callback') ? target : '/app';
  });
  return finishing;
}

export function signOut(): Promise<void> {
  return userManager().signoutRedirect();
}

export async function accessToken(): Promise<string | null> {
  return (await currentUser())?.access_token ?? null;
}
