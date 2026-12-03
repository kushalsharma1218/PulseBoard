import { stateLabel, type MonitorState } from '../lib/status';

export function StateMark({ state }: { state: MonitorState }) {
  return (
    <span className={`state state-${state}`}>
      <span className="state-dot" aria-hidden="true" />
      {stateLabel[state]}
    </span>
  );
}
