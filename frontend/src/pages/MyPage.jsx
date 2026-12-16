import { loginPath } from "../api/loginPath.js";
import { useEffect, useMemo, useState } from "react";

import {
    ArrowRight,
    BookOpen,
    CheckCircle2,
    Clock3,
    Code2,
    Target,
    ChartNoAxesCombined,
    UserRound,
    BookOpenCheck,
    MessagesSquare,
} from "lucide-react";

import { Experience } from "./Rankings.jsx";
import Header from "../components/Header.jsx";
import SubmissionViewer from "../components/SubmissionViewer.jsx";
import LearningActivity from "../components/LearningActivity.jsx";
import LearningModeComparison from "../components/LearningModeComparison.jsx";
import LearningPlanner from "../components/LearningPlanner.jsx";
import LearningWeaknessAnalysis from "../components/LearningWeaknessAnalysis.jsx";
import MyQnaActivity from "../components/MyQnaActivity.jsx";

import { getCurrentUser } from "../api/authApi.js";
import { getProblems } from "../api/problemsApi.js";
import { getMySubmissions } from "../api/submissionsApi.js";

import "../styles/MyPage.css";

const STATUS_LABELS = {
    ACCEPTED: "정답",
    WRONG_ANSWER: "오답",
    TIME_LIMIT: "시간 초과",
    TIME_LIMIT_EXCEEDED: "시간 초과",
    RUNTIME_ERROR: "실행 오류",
    COMPILE_ERROR: "컴파일 오류",
    OUTPUT_LIMIT: "출력 초과",
};

function formatDate(dateString) {
    if (!dateString) return "-";

    const [date, time = ""] = dateString.split("T");

    return `${date} ${time.slice(0, 5)}`.trim();
}

export default function MyPage() {
    const [activeTab, setActiveTab] = useState("analysis");

    const [user, setUser] = useState(null);
    const [submissions, setSubmissions] = useState([]);
    const [problems, setProblems] = useState([]);

    const [loading, setLoading] = useState(true);
    const [error, setError] = useState("");
    const [notLoggedIn, setNotLoggedIn] = useState(false);

    const [selectedSubmissionId, setSelectedSubmissionId] =
        useState(null);

    // 사용자 정보 및 제출 기록 조회
    useEffect(() => {
        let active = true;

        async function load() {
            try {
                const currentUser = await getCurrentUser();

                if (!active) return;

                if (!currentUser) {
                    setNotLoggedIn(true);
                    return;
                }

                const [records, problemList] = await Promise.all([
                    getMySubmissions(),
                    getProblems(),
                ]);

                if (!active) return;

                setUser(currentUser);

                setSubmissions(
                    Array.isArray(records) ? records : []
                );

                setProblems(
                    Array.isArray(problemList) ? problemList : []
                );
            } catch (err) {
                if (!active) return;

                if (err.status === 401) {
                    setNotLoggedIn(true);
                } else {
                    setError(
                        err.message ||
                        "학습 기록을 불러오지 못했습니다."
                    );
                }
            } finally {
                if (active) setLoading(false);
            }
        }

        load();

        return () => {
            active = false;
        };
    }, []);

    // 제출 통계 계산
    const stats = useMemo(() => {
        const accepted = submissions.filter(
            (item) => item.status === "ACCEPTED"
        );

        const solvedIds = new Set(
            accepted.map((item) => item.problemId)
        );

        const languageCounts = submissions.reduce(
            (counts, item) => {
                const language = item.language || "기타";

                counts[language] =
                    (counts[language] || 0) + 1;

                return counts;
            },
            {}
        );

        const languages = Object.entries(
            languageCounts
        ).sort((a, b) => b[1] - a[1]);

        return {
            total: submissions.length,
            accepted: accepted.length,
            solved: solvedIds.size,
            rate: submissions.length
                ? Math.round(
                    (accepted.length / submissions.length) * 100
                )
                : 0,
            languages,
        };
    }, [submissions]);

    const titles = useMemo(
        () =>
            new Map(
                problems.map((item) => [item.id, item.title])
            ),
        [problems]
    );

    return (
        <>
            <Header />

            <main className="my-page">
                <div className="my-container">
                    <div className="my-heading">
                        <span className="my-eyebrow">
                            MY LEARNING SPACE
                        </span>

                        <h1>
                            <UserRound size={29} />
                            마이페이지
                        </h1>

                        {!user && <p>나의 코딩 학습 기록과 목표를 관리하세요.</p>}
                    </div>
                    {user && <section className="xp-profile" aria-label="학습 프로필">
                        <h2>{user.nickname}님의 학습 현황</h2>
                        <Experience />
                    </section>}

                    {loading ? (
                        <section
                            className="my-empty"
                            role="status"
                        >
                            학습 정보를 불러오는 중입니다...
                        </section>
                    ) : notLoggedIn ? (
                        <section className="my-empty">
                            <h2>로그인이 필요합니다</h2>

                            <p>
                                로그인하면 학습 분석과 목표 관리,
                                Q&A 활동을 이용할 수 있어요.
                            </p>

                            <a
                                className="my-primary-link"
                                href={loginPath()}
                            >
                                로그인하기
                                <ArrowRight size={16} />
                            </a>
                        </section>
                    ) : error ? (
                        <section
                            className="my-empty"
                            role="alert"
                        >
                            <h2>
                                학습 정보를 불러오지 못했어요
                            </h2>

                            <p>{error}</p>

                            <button
                                type="button"
                                onClick={() =>
                                    window.location.reload()
                                }
                            >
                                다시 시도
                            </button>
                        </section>
                    ) : (
                        <>
                            <nav
                                className="my-tab-nav"
                                aria-label="마이페이지 메뉴"
                            >
                                <button
                                    type="button"
                                    className={`my-tab-button ${activeTab === "analysis"
                                            ? "active"
                                            : ""
                                        }`}
                                    onClick={() =>
                                        setActiveTab("analysis")
                                    }
                                    aria-pressed={
                                        activeTab === "analysis"
                                    }
                                >
                                    <ChartNoAxesCombined size={19} />
                                    학습 분석
                                </button>

                                <button
                                    type="button"
                                    className={`my-tab-button ${activeTab === "goals"
                                            ? "active"
                                            : ""
                                        }`}
                                    onClick={() =>
                                        setActiveTab("goals")
                                    }
                                    aria-pressed={
                                        activeTab === "goals"
                                    }
                                >
                                    <Target size={19} />
                                    학습 목표
                                </button>

                                <a
                                    href="/review"
                                    className="my-tab-button"
                                    style={{
                                        display: "inline-flex",
                                        alignItems: "center",
                                        justifyContent: "center",
                                        gap: "8px",
                                        textDecoration: "none",
                                    }}
                                >
                                    <BookOpenCheck size={19} />
                                    오답 복습
                                </a>

                                <button
                                    type="button"
                                    className={`my-tab-button ${activeTab === "qna"
                                            ? "active"
                                            : ""
                                        }`}
                                    onClick={() =>
                                        setActiveTab("qna")
                                    }
                                    aria-pressed={
                                        activeTab === "qna"
                                    }
                                >
                                    <MessagesSquare size={19} />
                                    Q&A 활동
                                </button>
                            </nav>

                            {activeTab === "analysis" && (
                                <div className="my-tab-content">
                                    <div className="my-section-heading">
                                        <h2>나의 학습 분석</h2>

                                        <p>
                                            문제 풀이 기록과 AI 활용 학습
                                            성과를 확인하세요.
                                        </p>
                                    </div>

                                    <div className="my-stat-grid">
                                        <div className="my-stat-card">
                                            <div className="my-stat-icon">
                                                <Code2 size={20} />
                                            </div>

                                            <span>총 제출 횟수</span>

                                            <strong>
                                                {stats.total}
                                                <small>회</small>
                                            </strong>
                                        </div>

                                        <div className="my-stat-card">
                                            <div className="my-stat-icon">
                                                <CheckCircle2 size={20} />
                                            </div>

                                            <span>정답 제출</span>

                                            <strong>
                                                {stats.accepted}
                                                <small>회</small>
                                            </strong>
                                        </div>

                                        <div className="my-stat-card">
                                            <div className="my-stat-icon">
                                                <BookOpen size={20} />
                                            </div>

                                            <span>해결한 문제</span>

                                            <strong>
                                                {stats.solved}
                                                <small>개</small>
                                            </strong>
                                        </div>

                                        <div className="my-stat-card">
                                            <div className="my-stat-icon">
                                                <Target size={20} />
                                            </div>

                                            <span>제출 정답률</span>

                                            <strong>
                                                {stats.rate}
                                                <small>%</small>
                                            </strong>
                                        </div>
                                    </div>

                                    <LearningActivity
                                        submissions={submissions}
                                    />

                                    <LearningModeComparison
                                        submissions={submissions}
                                    />

                                    <LearningWeaknessAnalysis
                                        submissions={submissions}
                                        problems={problems}
                                    />

                                    <div className="my-content-grid">
                                        <section className="my-panel">
                                            <div className="my-panel-title">
                                                <div>
                                                    <h2>
                                                        최근 제출 기록
                                                    </h2>

                                                    <p>
                                                        제출 결과를
                                                        최신순으로
                                                        확인할 수 있어요.
                                                    </p>
                                                </div>

                                                <Clock3 size={19} />
                                            </div>

                                            {submissions.length === 0 ? (
                                                <div className="my-panel-empty">
                                                    <p>
                                                        아직 제출한 코드가
                                                        없어요.
                                                    </p>

                                                    <a href="/problems">
                                                        첫 문제 풀러 가기
                                                        <ArrowRight
                                                            size={15}
                                                        />
                                                    </a>
                                                </div>
                                            ) : (
                                                <>
                                                <p className="xp-scroll-tip">좌우로 밀어 제출 기록을 확인하세요.</p>
                                                <div className="my-table-wrap" tabIndex={0} role="region" aria-label="제출 기록">
                                                    <table className="my-table">
                                                        <thead>
                                                            <tr>
                                                                <th>문제</th>
                                                                <th>언어</th>
                                                                <th>학습 모드</th>
                                                                <th>결과</th>
                                                                <th>통과</th>
                                                                <th>제출 일시</th>
                                                                <th>관리</th>
                                                            </tr>
                                                        </thead>

                                                        <tbody>
                                                            {submissions
                                                                .slice(0, 20)
                                                                .map((item) => (
                                                                    <tr
                                                                        key={item.id}
                                                                    >
                                                                        <td>
                                                                            <a
                                                                                href={`/problems/${item.problemId}`}
                                                                            >
                                                                                {titles.get(
                                                                                    item.problemId
                                                                                ) ||
                                                                                    `문제 #${item.problemId}`}
                                                                            </a>
                                                                        </td>

                                                                        <td>
                                                                            {item.language}
                                                                        </td>

                                                                        <td>
                                                                            {item.learningMode === "AI"
                                                                                ? "AI 활용"
                                                                                : item.learningMode === "DIRECT"
                                                                                    ? "직접 코딩"
                                                                                    : "기록 없음"}
                                                                        </td>

                                                                        <td>
                                                                            <span
                                                                                className={`my-result ${item.status === "ACCEPTED"
                                                                                        ? "my-result-ok"
                                                                                        : "my-result-fail"
                                                                                    }`}
                                                                            >
                                                                                {STATUS_LABELS[
                                                                                    item.status
                                                                                ] ||
                                                                                    item.status}
                                                                            </span>
                                                                        </td>

                                                                        <td>
                                                                            {item.passed}/
                                                                            {item.total}
                                                                        </td>

                                                                        <td>
                                                                            {formatDate(
                                                                                item.submittedAt
                                                                            )}
                                                                        </td>

                                                                        <td>
                                                                            <button
                                                                                type="button"
                                                                                className="my-code-view-btn"
                                                                                onClick={() =>
                                                                                    setSelectedSubmissionId(
                                                                                        item.id
                                                                                    )
                                                                                }
                                                                            >
                                                                                코드 보기
                                                                            </button>
                                                                        </td>
                                                                    </tr>
                                                                ))}
                                                        </tbody>
                                                    </table>
                                                </div>
                                                </>
                                            )}
                                        </section>

                                        <section className="my-panel my-language-panel">
                                            <div className="my-panel-title">
                                                <div>
                                                    <h2>
                                                        언어별 제출
                                                    </h2>

                                                    <p>
                                                        사용한 프로그래밍 언어
                                                    </p>
                                                </div>
                                            </div>

                                            {stats.languages.length === 0 ? (
                                                <div className="my-panel-empty">
                                                    <p>
                                                        아직 언어별 기록이
                                                        없어요.
                                                    </p>
                                                </div>
                                            ) : (
                                                stats.languages.map(
                                                    ([language, count]) => (
                                                        <div
                                                            className="my-language-row"
                                                            key={language}
                                                        >
                                                            <div className="my-language-meta">
                                                                <strong>
                                                                    {language}
                                                                </strong>

                                                                <span>
                                                                    {count}회
                                                                </span>
                                                            </div>

                                                            <div className="my-progress">
                                                                <div
                                                                    style={{
                                                                        width: `${(
                                                                            count /
                                                                            stats.total
                                                                        ) * 100}%`,
                                                                    }}
                                                                />
                                                            </div>
                                                        </div>
                                                    )
                                                )
                                            )}

                                            <p className="my-stat-note">
                                                정답률은 정답 제출 수를
                                                전체 제출 수로 나눈 값입니다.
                                                해결한 문제는 중복을
                                                제외합니다.
                                            </p>
                                        </section>
                                    </div>
                                </div>
                            )}

                            {activeTab === "goals" && (
                                <div className="my-tab-content">
                                    <div className="my-section-heading">
                                        <h2>나의 학습 목표</h2>

                                        <p>
                                            오늘의 학습 목표를 설정하고
                                            달성 현황을 확인하세요.
                                        </p>
                                    </div>

                                    <LearningPlanner
                                        submissions={submissions}
                                    />
                                </div>
                            )}

                            {activeTab === "qna" && (
                                <MyQnaActivity />
                            )}
                        </>
                    )}
                </div>
            </main>

            {selectedSubmissionId !== null && (
                <SubmissionViewer
                    key={selectedSubmissionId}
                    submissionId={selectedSubmissionId}
                    onClose={() =>
                        setSelectedSubmissionId(null)
                    }
                />
            )}
        </>
    );
}