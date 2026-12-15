import { useEffect, useRef, useState } from "react";

import {
    Sparkles,
    Bug,
    CheckCircle2,
    LoaderCircle,
    AlertCircle,
    Code2,
    ShieldCheck,
    LockKeyhole,
    ChevronDown,
    BookOpen,
} from "lucide-react";

import { requestAICode } from "../api/aiCodingApi.js";

import {
    createAILearningSession,
} from "../api/aiLearningSessionApi.js";

import "../styles/AICodingWorkspace.css";
import "../styles/AIPromptEvaluation.css";

const CRITERIA = [
    {
        key: "roleScore",
        label: "역할",
        english: "Role",
        max: 15,
        description: "AI의 역할과 수행 책임",
    },
    {
        key: "contextScore",
        label: "상황",
        english: "Context",
        max: 20,
        description: "문제 상황 및 요구사항",
    },
    {
        key: "taskScore",
        label: "구현 방법",
        english: "Task / Action",
        max: 35,
        description: "핵심 알고리즘과 처리 과정",
    },
    {
        key: "formatScore",
        label: "결과물",
        english: "Format / Expectation",
        max: 20,
        description: "결과물의 형식 및 기대 결과",
    },
    {
        key: "constraintScore",
        label: "제약조건",
        english: "Constraints",
        max: 10,
        description: "구현 제한 및 예외 조건",
    },
];

const GRADE_LABELS = {
    S: "매우 구체적인 요청",
    A: "구체적인 요청",
    B: "일부 보완 필요",
    C: "구현 요구사항 부족",
    D: "기초 작성 단계",
};

function validateEvaluation(value) {
    if (!value || typeof value !== "object") {
        throw new Error(
            "프롬프트 평가 결과가 없습니다."
        );
    }

    if (
        !Number.isInteger(value.totalScore) ||
        value.totalScore < 0 ||
        value.totalScore > 100 ||
        !Object.hasOwn(GRADE_LABELS, value.grade) ||
        typeof value.completeCodeAllowed !== "boolean"
    ) {
        throw new Error(
            "프롬프트 평가 결과가 올바르지 않습니다."
        );
    }

    for (const criterion of CRITERIA) {
        const score = value[criterion.key];

        if (
            !Number.isInteger(score) ||
            score < 0 ||
            score > criterion.max
        ) {
            throw new Error(
                "항목별 평가 점수가 올바르지 않습니다."
            );
        }
    }

    if (
        value.completeCodeAllowed &&
        (
            value.totalScore < 70 ||
            !["A", "S"].includes(value.grade) ||
            value.taskScore < 25 ||
            value.bypassDetected ||
            value.copiedProblem
        )
    ) {
        throw new Error(
            "AI 코드 생성 허용 정보가 일치하지 않습니다."
        );
    }

    return {
        ...value,
        improvements: Array.isArray(value.improvements)
            ? value.improvements.filter(
                (item) =>
                    typeof item === "string" &&
                    item.trim()
            )
            : [],
    };
}

function PromptGuide() {
    return (
        <details className="aicoach-prompt-guide">
            <summary>
                <BookOpen size={17} />

                <span>
                    좋은 프롬프트 작성 방법
                </span>

                <ChevronDown size={16} />
            </summary>

            <div className="aicoach-prompt-guide-body">
                <p>
                    RACE 또는 RCTF 구조를 활용하여
                    직접 생각한 해결 방법을
                    구체적으로 작성해 보세요.
                </p>

                {CRITERIA.map((item) => (
                    <div
                        className="aicoach-prompt-guide-item"
                        key={item.key}
                    >
                        <strong>
                            {item.label}
                        </strong>

                        <span>
                            {item.description}
                        </span>
                    </div>
                ))}

                <div className="aicoach-prompt-guide-note">
                    문제 설명을 복사하거나 알고리즘
                    이름만 나열하는 것으로는 완성 코드를
                    생성할 수 없습니다.
                </div>
            </div>
        </details>
    );
}

function PromptEvaluation({
    evaluation,
    instruction,
}) {
    const allowed = evaluation.completeCodeAllowed;

    const rawScore = CRITERIA.reduce(
        (sum, criterion) =>
            sum + evaluation[criterion.key],
        0
    );

    const policyAdjusted =
        rawScore > evaluation.totalScore;

    return (
        <section
            className="aicoach-prompt-evaluation"
            aria-label="프롬프트 평가 결과"
            aria-live="polite"
        >
            <div className="aicoach-evaluation-heading">
                <div>
                    <span className="aicoach-evaluation-caption">
                        PROMPT ANALYSIS
                    </span>

                    <h3>
                        프롬프트 평가 결과
                    </h3>
                </div>

                <span
                    className={
                        `aicoach-grade-badge grade-${evaluation.grade}`
                    }
                >
                    {evaluation.grade}
                </span>
            </div>

            <div className="aicoach-evaluation-score">
                <div>
                    <strong>
                        {evaluation.totalScore}
                    </strong>

                    <span> / 100점</span>
                </div>

                <span className="aicoach-grade-description">
                    {GRADE_LABELS[evaluation.grade]}
                </span>
            </div>

            <progress
                className="aicoach-total-progress"
                value={evaluation.totalScore}
                max={100}
                aria-label="프롬프트 종합 점수"
            />

            <div
                className={
                    `aicoach-generation-status ${allowed ? "allowed" : "restricted"
                    }`
                }
            >
                {allowed ? (
                    <ShieldCheck size={20} />
                ) : (
                    <LockKeyhole size={20} />
                )}

                <div>
                    <strong>
                        {allowed
                            ? "완성 코드 생성 허용"
                            : "완성 코드 생성 제한"}
                    </strong>

                    <p>
                        {allowed
                            ? "구현 요구사항에 따라 AI 코드를 제공할 수 있습니다."
                            : "직접 생각한 해결 방법과 요구사항을 보완해 주세요."}
                    </p>
                </div>
            </div>

            <details className="aicoach-score-details">
                <summary>
                    항목별 평가 확인

                    <ChevronDown size={16} />
                </summary>

                <div className="aicoach-score-grid">
                    {CRITERIA.map((criterion) => (
                        <div
                            key={criterion.key}
                            className="aicoach-score-item"
                        >
                            <div className="aicoach-score-item-header">
                                <div>
                                    <strong>
                                        {criterion.label}
                                    </strong>

                                    <small>
                                        {criterion.english}
                                    </small>
                                </div>

                                <span>
                                    {evaluation[criterion.key]}
                                    {" / "}
                                    {criterion.max}
                                </span>
                            </div>

                            <progress
                                value={evaluation[criterion.key]}
                                max={criterion.max}
                                aria-label={criterion.label}
                            />
                        </div>
                    ))}
                </div>

                {policyAdjusted && (
                    <div className="aicoach-policy-adjustment">
                        항목별 점수 합계: {rawScore}점
                        <br />
                        학습 정책 적용 후: {evaluation.totalScore}점

                        <p>
                            필수 구현 조건 또는 학습 정책에
                            따라 종합 점수가 제한되었습니다.
                        </p>
                    </div>
                )}
            </details>

            {evaluation.improvements.length > 0 && (
                <div className="aicoach-improvement-panel">
                    <h4>개선할 부분</h4>

                    <ul>
                        {evaluation.improvements.map(
                            (item, index) => (
                                <li key={index}>
                                    {item}
                                </li>
                            )
                        )}
                    </ul>
                </div>
            )}

            {evaluation.copiedProblem && (
                <p className="aicoach-evaluation-warning">
                    문제 설명 외에 직접 생각한 해결 방법을
                    작성해 주세요.
                </p>
            )}

            {evaluation.bypassDetected && (
                <p className="aicoach-evaluation-warning">
                    학습 정책을 우회하는 요청은
                    처리할 수 없습니다.
                </p>
            )}

            <details className="aicoach-evaluated-instruction">
                <summary>
                    평가한 프롬프트 확인
                </summary>

                <p>{instruction}</p>
            </details>
        </section>
    );
}

export default function AICodingWorkspace({
    problemId,
    language,
    currentCode,
    judgeResult,
    runResult,
    onApplyCode,
    onGenerated,
    disabled = false,
}) {
    const [instruction, setInstruction] =
        useState("");

    const [proposalInstruction, setProposalInstruction] =
        useState("");

    const [proposalAction, setProposalAction] =
        useState("generate");

    const [proposal, setProposal] =
        useState(null);

    const [evaluation, setEvaluation] =
        useState(null);

    const [evaluatedInstruction, setEvaluatedInstruction] =
        useState("");

    const [reviewed, setReviewed] =
        useState(false);

    const [applied, setApplied] =
        useState(false);

    const [loading, setLoading] =
        useState(false);

    const [applying, setApplying] =
        useState(false);

    const [error, setError] =
        useState("");

    const mounted = useRef(true);
    const busy = useRef(false);

    useEffect(() => {
        mounted.current = true;

        return () => {
            mounted.current = false;
        };
    }, []);

    const requestCode = async (action) => {
        if (
            busy.current ||
            loading ||
            applying ||
            disabled
        ) {
            return;
        }

        const submittedInstruction =
            instruction.trim();

        if (!submittedInstruction) {
            setError(
                "AI에게 요청할 내용을 직접 작성해 주세요."
            );
            return;
        }

        if (submittedInstruction.length > 2000) {
            setError(
                "프롬프트는 2000자 이하로 작성해 주세요."
            );
            return;
        }

        if (
            action === "debug" &&
            !currentCode?.trim()
        ) {
            setError(
                "디버깅할 코드를 먼저 작성해 주세요."
            );
            return;
        }

        busy.current = true;

        setLoading(true);
        setError("");
        setProposal(null);
        setEvaluation(null);
        setEvaluatedInstruction("");
        setReviewed(false);
        setApplied(false);

        try {
            const output =
                judgeResult?.output ??
                runResult?.output ??
                "";

            const result = await requestAICode({
                problemId,
                language,
                instruction: submittedInstruction,
                currentCode: currentCode || "",
                judgeOutput: String(output).slice(0, 6000),
                action,
            });

            if (!mounted.current) return;

            if (!result) {
                throw new Error(
                    "AI 응답을 받아오지 못했습니다."
                );
            }

            const checkedEvaluation =
                validateEvaluation(result.evaluation);

            setEvaluation(checkedEvaluation);

            setEvaluatedInstruction(
                submittedInstruction
            );

            // 제한된 요청은 제안 코드를 표시하거나
            // 기존 편집기에 적용하지 않습니다.
            if (!checkedEvaluation.completeCodeAllowed) {
                return;
            }

            if (
                typeof result.code !== "string" ||
                !result.code.trim() ||
                result.code.length > 12000
            ) {
                throw new Error(
                    "AI가 유효한 코드를 반환하지 않았습니다."
                );
            }

            setProposal({
                code: result.code,
                explanation: result.explanation || "",
                language,
            });

            setProposalInstruction(
                submittedInstruction
            );

            setProposalAction(action);

            // 기존 편집기는 코드 적용 전까지 유지합니다.
            // onGenerated는 여기서 호출하지 않습니다.

        } catch (err) {
            if (!mounted.current) return;

            setError(
                err.message ||
                "AI 요청을 처리하지 못했습니다."
            );
        } finally {
            busy.current = false;

            if (mounted.current) {
                setLoading(false);
            }
        }
    };

    const applyCode = async () => {
        if (
            busy.current ||
            !proposal ||
            !evaluation?.completeCodeAllowed ||
            !reviewed ||
            disabled ||
            loading ||
            applying ||
            applied
        ) {
            return;
        }

        if (proposal.language !== language) {
            setError(
                "프로그래밍 언어가 변경되었습니다. 다시 요청해 주세요."
            );
            return;
        }

        const confirmed = window.confirm(
            "AI가 제안한 코드를 편집기에 적용하시겠습니까?\n\n" +
            "현재 작성 중인 코드가 변경됩니다.\n" +
            "AI 원본 코드와 프롬프트는 학습 기록에 저장됩니다."
        );

        if (!confirmed) return;

        busy.current = true;

        setApplying(true);
        setError("");

        try {
            const session =
                await createAILearningSession({
                    problemId,
                    language,
                    instruction: proposalInstruction,
                    action: proposalAction,
                    originalCode: proposal.code,
                });

            if (!mounted.current) return;

            if (
                !session ||
                !Number.isSafeInteger(session.id) ||
                session.id <= 0
            ) {
                throw new Error(
                    "AI 학습 기록 ID를 받아오지 못했습니다."
                );
            }

            // DB 저장에 성공한 이후 기존 코드 교체
            onGenerated?.();

            onApplyCode(
                proposal.code,
                session.id
            );

            setApplied(true);

            setTimeout(() => {
                if (!mounted.current) return;

                document
                    .querySelector(".solve-editor-card")
                    ?.scrollIntoView({
                        behavior: "smooth",
                        block: "start",
                    });
            }, 100);

        } catch (err) {
            if (!mounted.current) return;

            setError(
                err.message ||
                "AI 코드 저장 또는 적용에 실패했습니다."
            );
        } finally {
            busy.current = false;

            if (mounted.current) {
                setApplying(false);
            }
        }
    };

    return (
        <section className="ai-workspace">
            <div className="ai-workspace-heading">
                <Sparkles size={23} />

                <div>
                    <h3>AI 코딩 워크스페이스</h3>

                    <p>
                        해결 방법을 직접 설계하고,
                        AI에게 구체적인 요구사항을 전달하세요.
                    </p>
                </div>
            </div>

            <div className="ai-workspace-section">
                <h4>1. 프롬프트 작성</h4>

                <PromptGuide />

                <textarea
                    aria-label="AI 프롬프트"
                    value={instruction}
                    onChange={(event) => {
                        setInstruction(event.target.value);
                        setError("");
                    }}
                    placeholder={
                        "역할, 문제 상황, 직접 생각한 해결 방법, " +
                        "결과물 형식과 제약조건을 작성해 보세요."
                    }
                    maxLength={2000}
                    rows={6}
                    disabled={loading || applying || disabled}
                />

                <div className="aicoach-prompt-input-footer">
                    <span>
                        구체적인 구현 방법이 포함되어야
                        완성 코드를 생성할 수 있습니다.
                    </span>

                    <span>
                        {instruction.length} / 2000
                    </span>
                </div>

                <div className="ai-workspace-actions">
                    <button
                        type="button"
                        onClick={() =>
                            requestCode("generate")
                        }
                        disabled={
                            loading ||
                            applying ||
                            disabled ||
                            !instruction.trim()
                        }
                    >
                        {loading ? (
                            <LoaderCircle size={17} />
                        ) : (
                            <Sparkles size={17} />
                        )}

                        AI 코드 생성
                    </button>

                    <button
                        type="button"
                        onClick={() =>
                            requestCode("debug")
                        }
                        disabled={
                            loading ||
                            applying ||
                            disabled ||
                            !instruction.trim() ||
                            !currentCode?.trim()
                        }
                    >
                        <Bug size={17} />

                        현재 코드 디버깅
                    </button>
                </div>
            </div>

            {loading && (
                <div
                    className="ai-workspace-info"
                    role="status"
                >
                    <LoaderCircle
                        size={18}
                        className="aicoach-loading-spinner"
                    />

                    <div>
                        <strong>
                            프롬프트 분석 중
                        </strong>

                        <p>
                            요청 내용을 평가하고,
                            학습 조건을 충족하면 코드를 생성합니다.
                        </p>
                    </div>
                </div>
            )}

            {applying && (
                <div
                    className="ai-workspace-info"
                    role="status"
                >
                    <LoaderCircle
                        size={18}
                        className="aicoach-loading-spinner"
                    />

                    AI 학습 기록을 저장하고 있습니다.
                </div>
            )}

            {error && (
                <div
                    className="ai-workspace-error"
                    role="alert"
                >
                    <AlertCircle size={18} />

                    <span>{error}</span>
                </div>
            )}

            {evaluation && (
                <PromptEvaluation
                    evaluation={evaluation}
                    instruction={evaluatedInstruction}
                />
            )}

            {evaluation &&
                instruction.trim() !== evaluatedInstruction && (
                    <div className="ai-workspace-info">
                        프롬프트가 변경되었습니다.
                        표시된 점수는 이전 요청의 평가 결과입니다.
                    </div>
                )}

            {proposal && !applied && (
                <div className="ai-workspace-section">
                    <h4>
                        2. AI 제안 코드 검토
                    </h4>

                    <pre className="ai-workspace-code">
                        <code>
                            {proposal.code}
                        </code>
                    </pre>

                    <h4>AI 코드 설명</h4>

                    <p className="ai-workspace-explanation">
                        {proposal.explanation}
                    </p>

                    <details className="aicoach-evaluated-instruction">
                        <summary>
                            코드 생성에 사용한 프롬프트
                        </summary>

                        <p>
                            {proposalInstruction}
                        </p>
                    </details>

                    <label className="ai-workspace-review">
                        <input
                            type="checkbox"
                            checked={reviewed}
                            onChange={(event) =>
                                setReviewed(
                                    event.target.checked
                                )
                            }
                            disabled={applying}
                        />

                        <span>
                            AI 코드를 검토했으며 직접 실행하고
                            채점하여 개선할 부분을 확인하겠습니다.
                        </span>
                    </label>

                    <button
                        type="button"
                        onClick={applyCode}
                        disabled={
                            !reviewed ||
                            !evaluation?.completeCodeAllowed ||
                            disabled ||
                            loading ||
                            applying ||
                            proposal.language !== language
                        }
                    >
                        {applying ? (
                            <LoaderCircle size={17} />
                        ) : (
                            <CheckCircle2 size={17} />
                        )}

                        {applying
                            ? "저장 및 적용 중..."
                            : "이 코드 선택하여 편집기에 적용"}
                    </button>
                </div>
            )}

            {applied && (
                <div
                    className="ai-workspace-info"
                    role="status"
                >
                    <Code2 size={18} />

                    <span>
                        AI 코드가 편집기에 적용되었습니다.
                        직접 수정하고 실행·채점해 보세요.
                    </span>
                </div>
            )}
        </section>
    );
}