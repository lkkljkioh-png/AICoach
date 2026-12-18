
const API_BASE_URL = "http://localhost:8080/api";

async function request(url, options = {}) {
    const response = await fetch(`${API_BASE_URL}${url}`, {
        ...options,
        credentials: "include",
    });

    if (!response.ok) {
        if ([429, 503].includes(response.status) && response.headers.get("Retry-After")) {
            throw new Error("채점 대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요.");
        }
        let message = `API 요청 실패 (${response.status})`;

        try {
            const data = await response.json();
            message = data.detail || data.message || message;
        } catch {
            // JSON이 아닌 오류 응답 처리
        }

        throw Object.assign(new Error(message), { status: response.status });
    }

    return response.json();
}

export function getProblems() {
    return request("/problems");
}

export function getProblemById(id) {
    return request(`/problems/${id}`);
}

export function judgeRequestId() {
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    return Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
}

export function postCode(id, action, language, code, learningMode, requestId = judgeRequestId()) {
    const body = JSON.stringify({ language, code, learningMode });
    const path = `/problems/${id}/${action}`;
    return request(path, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            "Idempotency-Key": requestId,
            Prefer: "respond-async",
        },
        body,
    });
}

export function getJudgeJob({ jobId, requestId }, signal) {
    const path = jobId ? encodeURIComponent(jobId) : `request/${encodeURIComponent(requestId)}`;
    return request(`/judge/jobs/${path}`, { signal, cache: "no-store" });
}

export function cancelJudgeJob(jobId, signal) {
    return request(`/judge/jobs/${encodeURIComponent(jobId)}/cancel`, { method: "POST", signal });
}

export function runProblem(id, language, code) {
    return postCode(id, "run", language, code);
}

export function submitProblem(id, language, code, learningMode) {
    return postCode(
        id,
        "submit",
        language,
        code,
        learningMode
    );
}
