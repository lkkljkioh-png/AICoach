import { useEffect, useRef, useState } from "react";
import { judgeRequestId } from "../api/problemsApi.js";

export function useProblemJob(admin, complete, onError) {
    const path = admin ? "admin/problems" : "learning/personalized-problems";
    const storage = "problem-job:" + path;
    const [key, setKey] = useState(() => sessionStorage.getItem(storage));
    const [progress, setProgress] = useState("");
    const [canCancel, setCanCancel] = useState(false);
    const submitting = useRef(false);
    const callbacks = useRef({ complete, onError });
    useEffect(() => { callbacks.current = { complete, onError }; });

    const url = "http://localhost:8080/api/" + path + "/jobs/" + encodeURIComponent(key);

    useEffect(() => {
        if (!key) return;
        let timer, misses = 0;
        const controller = new AbortController();
        const { signal } = controller;
        async function poll() {
            let ticket, failure, needsLogin = false;
            try {
                const response = await fetch(url, {
                    credentials: "include", cache: "no-store",
                    signal: AbortSignal.any([signal, AbortSignal.timeout(10000)]),
                });
                if (response.ok) {
                    ticket = await response.json();
                    misses = 0;
                } else if ([401, 403].includes(response.status)) {
                    needsLogin = true;
                    failure = "로그인 및 접근 권한을 확인해 주세요.";
                } else if (response.status === 404 && ++misses >= 5) {
                    failure = "요청을 찾을 수 없습니다. 저장 목록을 확인해 주세요.";
                }
            } catch {
                // A lost response is not a failed job. Never repeat a POST here.
            }
            if (signal.aborted) return;
            const state = ticket?.jobStatus;
            if (["FAILED", "TIMEOUT", "CANCELLED"].includes(state)) {
                failure = ticket.message || (state === "CANCELLED" ? "작업을 취소했습니다." : "작업 시간이 초과되었습니다.");
            }
            if (failure || state === "COMPLETED") {
                // A backend restart may invalidate the session. Keep the key for re-login.
                if (!needsLogin) sessionStorage.removeItem(storage);
                setKey(null);
                setProgress("");
                setCanCancel(false);
                if (failure) callbacks.current.onError(failure);
                else callbacks.current.complete(ticket.kind, ticket.result);
                return;
            }
            if (ticket) {
                setCanCancel(true);
                const count = ticket.passed + "/25";
                setProgress({
                    QUEUED: "생성 요청 접수",
                    GENERATING: "AI 문제 생성 중",
                    WAITING: ticket.language + " 정답 검증 대기 · " + count,
                    VALIDATING: ticket.language + " 정답 검증 중 · " + count,
                    VERIFIED: "검증 완료 · 문제 저장 중",
                }[state]);
            } else setProgress("작업 상태를 다시 확인하고 있습니다.");
            timer = setTimeout(poll, ticket ? 1000 : 3000);
        }
        poll();
        return () => { controller.abort(); clearTimeout(timer); };
    }, [key, storage, url]);

    async function start(kind, submit) {
        if (key || submitting.current) return;
        submitting.current = true;
        const id = judgeRequestId();
        try {
            sessionStorage.setItem(storage, id);
            const response = await submit(id);
            if (response.jobId) setKey(id);
            else {
                sessionStorage.removeItem(storage);
                callbacks.current.complete(kind, response);
            }
        } catch (err) {
            if (!err.status && sessionStorage.getItem(storage) === id) setKey(id);
            else {
                sessionStorage.removeItem(storage);
                const message = {
                    400: "문제 내용과 입력 형식을 확인해 주세요.",
                    401: "다시 로그인해 주세요.",
                    403: "문제 작업 권한이 없습니다.",
                    409: "저장 한도 또는 중복 요청을 확인해 주세요.",
                    429: "진행 중인 작업이 있거나 요청 한도를 초과했습니다. 잠시 후 다시 시도해 주세요.",
                    503: "문제 대기열이 혼잡합니다. 잠시 후 다시 시도해 주세요.",
                }[err.status];
                callbacks.current.onError(message || "문제 요청을 처리하지 못했습니다.");
            }
        } finally {
            submitting.current = false;
        }
    }

    async function cancel() {
        setCanCancel(false);
        try {
            const response = await fetch(url + "/cancel", { method: "POST", credentials: "include",
                signal: AbortSignal.timeout(10000) });
            if (!response.ok) throw new Error();
        } catch {
            callbacks.current.onError("취소 여부를 확인하지 못했습니다. 작업 상태를 확인해 주세요.");
        }
    }
    return { busy: Boolean(key), progress, start, cancel: canCancel ? cancel : null };
}
