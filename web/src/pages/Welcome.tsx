import { signIn, signUp } from '../auth';

/** What a signed-out visitor sees at /app. */
export function WelcomePage() {
  return (
    <main className="welcome">
      <img src="/favicon.svg" alt="" width={48} height={48} />
      <h1>Know when your site stops answering</h1>
      <p className="lede">Pulseboard checks your websites and APIs from several regions, alerts you when they go
        down, and keeps a public status page your customers can follow.</p>
      <div className="actions">
        <button type="button" className="button" onClick={() => signUp()}>Create an account</button>
        <button type="button" className="button quiet" onClick={() => signIn('/app')}>Sign in</button>
      </div>
    </main>
  );
}
