import { CircleCheck, CircleAlert, Clock, LoaderCircle, Ban } from "lucide-react";
import "../styles/JudgeJobStatus.css";

const states = {
    SENDING: ["채점 요청 접수 중", LoaderCircle],
    RESTORING: ["채점 상태 확인 중", LoaderCircle],
    QUEUED: ["요청 접수 · 대기 중", Clock],
    RUNNING: ["실행 중", LoaderCircle],
    COMPLETED: ["채점 완료", CircleCheck],
    FAILED: ["채점 실패", CircleAlert],
    TIMEOUT: ["작업 시간 초과", Clock],
    CANCELLED: ["작업 취소됨", Ban],
};

export default function JudgeJobStatus({ job, stale, cancel, cancelling, verdict }) {
    const [title, Icon] = states[job.state];
    const canCancel = job.receipt.jobId && ["QUEUED", "RUNNING"].includes(job.state);
    const hint = job.error || (job.reconnect ? "연결을 다시 확인하고 있습니다." :
        job.state === "FAILED" ? "채점 서비스에 문제가 생겼습니다. 잠시 후 다시 시도해 주세요." :
        job.state === "TIMEOUT" ? "작업 기한이 지났습니다. 다시 요청해 주세요." : null);
    return (
        <div className="judge-job" data-state={job.state}>
            <Icon size={18} aria-hidden="true" />
            <div role="status" aria-live="polite">
                <strong>{job.receipt.action === "run" && job.state === "COMPLETED" ? "실행 완료" : title}</strong>
                {stale && <span>이전 코드 기준 · {job.receipt.language} {verdict}</span>}
                {hint && <span>{hint}</span>}
                {canCancel && job.cancelError && <span>취소 여부를 확인해 주세요.</span>}
            </div>
            {canCancel && <button type="button" disabled={cancelling} onClick={cancel}>
                {cancelling ? "취소 중…" : "작업 취소"}
            </button>}
        </div>
    );
}
