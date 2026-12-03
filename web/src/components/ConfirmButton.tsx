import { useState } from 'react';

interface Props {
  label: string;
  confirmLabel: string;
  question: string;
  onConfirm: () => Promise<void> | void;
}

/** A destructive action that asks once, in place, before it happens. */
export function ConfirmButton({ label, confirmLabel, question, onConfirm }: Props) {
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  if (!asking) {
    return <button type="button" className="button quiet danger" onClick={() => setAsking(true)}>{label}</button>;
  }
  return (
    <span className="confirm" role="group" aria-label={question}>
      <span>{question}</span>
      <button type="button" className="button danger" disabled={busy} onClick={async () => {
        setBusy(true);
        try {
          await onConfirm();
        } finally {
          setBusy(false);
          setAsking(false);
        }
      }}>{confirmLabel}</button>
      <button type="button" className="button quiet" onClick={() => setAsking(false)}>Cancel</button>
    </span>
  );
}
