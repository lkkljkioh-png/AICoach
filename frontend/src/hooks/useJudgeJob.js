import { useCallback, useEffect, useRef, useState } from "react";
import { cancelJudgeJob, getJudgeJob, judgeRequestId, postCode } from "../api/problemsApi.js";

const active = new Set(["SENDING", "RESTORING", "QUEUED", "RUNNING"]);
const terminal = new Set(["COMPLETED", "FAILED", "TIMEOUT", "CANCELLED"]);

export function receiptKey(problem, user) {
    return `aicoach:job:${user ?? "guest"}:${problem}`;
}

function persist(key, receipt) {
    try {
        if (receipt) sessionStorage.setItem(key, JSON.stringify(receipt));
        else sessionStorage.removeItem(key);
    } catch { /* Browsing without storage still supports live results. */ }
}

export function readReceipt(key) {
    try {
        const saved = JSON.parse(sessionStorage.getItem(key));
        if (saved && Date.now() - saved.created < 86400000 &&
            /^[a-f0-9]{32}$/.test(saved.requestId) && ["run", "submit"].includes(saved.action)) return saved;
    } catch { /* Do not trust damaged browser state. */ }
    return null;
}

async function digest(code) {
    if (!crypto.subtle) return null;
    const data = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(code));
    return Array.from(new Uint8Array(data), b => b.toString(16).padStart(2, "0")).join("");
}

function validate(ticket, expectedId) {
    if (!ticket.jobId || (expectedId && expectedId !== ticket.jobId) ||
        (!["QUEUED", "RUNNING"].includes(ticket.jobStatus) && !terminal.has(ticket.jobStatus))) {
        throw new Error("채점 상태를 확인할 수 없습니다.");
    }
    return ticket;
}

function updated(job, ticket) {
    return {
        ...job, state: ticket.jobStatus, result: ticket.result, reconnect: false,
        receipt: { ...job.receipt, jobId: ticket.jobId },
    };
}

export default function useJudgeJob({ problemId, user, code, language, mode, sessionId }) {
    const [job, setJob] = useState(null);
    const [cancelling, setCancelling] = useState(false);
    const lock = useRef(false);
    const key = receiptKey(problemId, user);
    const receipt = job?.receipt;
    const pending = active.has(job?.state);
    const polling = pending && job.state !== "SENDING" && !cancelling;
    const stale = !!receipt && (job.source !== code || receipt.language !== language || receipt.mode !== mode);

    const recover = useCallback(async (saved, restoredCode) => {
        if (!saved || lock.current) return;
        const match = saved.digest && saved.digest === await digest(restoredCode);
        if (lock.current) return;
        setJob({ receipt: saved, source: match ? restoredCode : null, state: "RESTORING" });
    }, []);

    async function start(action) {
        if (lock.current || pending) return;
        lock.current = true;
        const info = { requestId: judgeRequestId(), action, language, mode, sessionId, created: Date.now() };
        const current = { receipt: info, source: code, state: "SENDING" };
        setJob(current);
        persist(key, info);
        try {
            const saved = { ...info, digest: await digest(code) };
            persist(key, saved);
            const reply = await postCode(problemId, action, language, code,
                action === "submit" ? (mode === "ai" ? "AI" : "DIRECT") : undefined, info.requestId);
            // The default non-queue configuration still returns the original verdict.
            if (!reply.jobId && reply.status) {
                persist(key, null);
                setJob({ ...current, state: "COMPLETED", result: reply });
                return;
            }
            const next = updated({ ...current, receipt: saved }, validate(reply));
            persist(key, next.receipt);
            setJob(next);
        } catch (error) {
            if (error instanceof TypeError || error instanceof SyntaxError || error.name === "TimeoutError") {
                // Look up a lost acknowledgement. Never automatically submit a second time.
                setJob({ ...current, state: "RESTORING", reconnect: true });
            } else {
                persist(key, null);
                setJob({ ...current, state: "FAILED", error: error.message });
            }
        } finally {
            lock.current = false;
        }
    }

    const jobId = receipt?.jobId;
    const requestId = receipt?.requestId;
    useEffect(() => {
        if (!polling) return;
        const controller = new AbortController();
        let timer, failures = 0, reads = 0, inFlight = false;
        const schedule = delay => {
            clearTimeout(timer);
            timer = setTimeout(check, document.hidden ? Math.max(delay, 8000) : delay);
        };
        async function check() {
            if (controller.signal.aborted || inFlight) return;
            inFlight = true;
            try {
                const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]);
                const ticket = await getJudgeJob({ jobId, requestId }, signal);
                if (controller.signal.aborted) return;
                validate(ticket, jobId);
                failures = 0;
                if (!jobId) {
                    const saved = readReceipt(key);
                    if (saved?.requestId === requestId) persist(key, { ...saved, jobId: ticket.jobId });
                }
                setJob(previous => previous?.receipt.requestId === requestId && active.has(previous.state)
                    ? updated(previous, ticket) : previous);
                if (jobId && !terminal.has(ticket.jobStatus)) {
                    reads++;
                    schedule(reads < 6 ? 900 : reads < 16 ? 2000 : 5000);
                }
            } catch (error) {
                if (controller.signal.aborted) return;
                failures++;
                if ([401, 403, 410].includes(error.status) ||
                    (error.status === 404 && (jobId || failures >= 3))) {
                    // A server restart can invalidate the login. Keep the receipt for re-login.
                    if (!jobId || error.status === 410) persist(key, null);
                    setJob(previous => ({ ...previous, state: "FAILED", reconnect: false,
                        error: "작업을 찾을 수 없습니다. 로그인 상태와 제출 기록을 확인해 주세요." }));
                    return;
                }
                setJob(previous => ({ ...previous, reconnect: true }));
                schedule(Math.min(15000, 1000 * 2 ** (failures - 1)));
            } finally {
                inFlight = false;
            }
        }
        function wake() {
            if (!inFlight) schedule(document.hidden ? 8000 : 0);
        }
        schedule(0);
        document.addEventListener("visibilitychange", wake);
        window.addEventListener("online", wake);
        return () => {
            controller.abort();
            clearTimeout(timer);
            document.removeEventListener("visibilitychange", wake);
            window.removeEventListener("online", wake);
        };
    }, [key, jobId, requestId, polling]);

    async function cancel() {
        if (!jobId || cancelling || !pending || lock.current) return;
        lock.current = true;
        setCancelling(true);
        try {
            const ticket = await cancelJudgeJob(jobId, AbortSignal.timeout(8000));
            setJob(updated(job, validate(ticket, jobId)));
        } catch {
            setJob(previous => ({ ...previous, cancelError: true, reconnect: true }));
        } finally {
            setCancelling(false);
            lock.current = false;
        }
    }

    return { job, pending, stale, start, cancel, cancelling, recover };
}
