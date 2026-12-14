import Native from './NativeWebfon';

type Token = string | null | undefined;
type GetToken = (jkt: string) => Token | Promise<Token>;
type Handler = (name: string, payload: any) => void;

let getToken: GetToken | undefined;
let handler: Handler | undefined;

Native.onToken(async ({ id, jkt }) => {
  try {
    Native.token(id, (await getToken?.(jkt)) ?? null, false);
  } catch (error) {
    console.warn('Webfon: getToken failed, the member stays as they were.', error);
    Native.token(id, null, true);
  }
});
Native.onWidget(({ name, payload }) => handler?.(name, payload && JSON.parse(payload)));

/** Webfon's widget in a React Native app: the iOS and Android SDKs, as they are. */
export const Webfon = {
  /** Webfon's domain. "webfon.dev" is Webfon's test environment. Set before `start`. */
  domain: 'webfon.io',

  /**
   * Starts the SDK for a provider: its widget's ID in the panel. `getToken` is your custom login: your backend's token for the
   * signed-in user, signed with the provider's secret key, `cnf.jkt` the given jkt; null for a visitor. Throw when your backend
   * cannot answer: the member stays signed in. Call `start` again when your user signs in or out: `getToken` runs again.
   */
  start(providerId: string, login?: GetToken): void {
    getToken = login;
    Native.start(providerId, Webfon.domain, !!login);
  },

  /**
   * The screen the visitor is on, for the agents' Engage list: its title and, when it has one, its https address. The same screen
   * again is no new one.
   */
  setScreen(title: string, url?: string): void {
    Native.setScreen(title, url ?? null);
  },

  /** Opens the widget. Opened this way it stays open until its close button. */
  open(): void {
    Native.open();
  },

  /** Signs the member out: the widget's sign-in and your custom login's token are dropped, the visitor stays. */
  logout(): void {
    Native.logout();
  },

  /**
   * The widget's events (open, close, login, logout, conversation_started, call_answered, call_ended, message, as on the web), while
   * it is open or behind its launcher. One handler: a second call replaces it. Your screens stay live under the widget and are not
   * told of it: a video there is paused on `open` and resumed on `close`.
   */
  onEvent(next: Handler): void {
    handler = next;
  },
};
