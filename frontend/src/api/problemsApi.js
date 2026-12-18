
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

        throw new Error(message);
    }

    return response.json();
}

export function getProblems() {
    return request("/problems");
}

export function getProblemById(id) {
    return request(`/problems/${id}`);
}

function postCode(id, action, language, code, learningMode) {
    const body = JSON.stringify({ language, code, learningMode });
    const path = `/problems/${id}/${action}`;
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    const requestId = Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
    return request(path, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            "Idempotency-Key": requestId,
        },
        body,
    });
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
