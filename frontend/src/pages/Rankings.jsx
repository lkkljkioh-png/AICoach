import { useState, useEffect } from "react";
import Header from "../components/Header.jsx";
import "../styles/Rankings.css";

const rank = entry => entry ? `${entry.rank}위` : "순위 없음";

function useRankings() {
    const [data, setData] = useState(null);
    const [attempt, retry] = useState(0);
    useEffect(() => {
        const controller = new AbortController();
        fetch("http://localhost:8080/api/rankings", {
            credentials: "include", signal: controller.signal
        }).then(response => {
            if (!response.ok) throw Error();
            return response.json();
        }).then(setData).catch(() => {
            if (!controller.signal.aborted) setData(false);
        });
        return () => controller.abort();
    }, [attempt]);
    const status = data === false
        ? <p role="alert">랭킹을 불러오지 못했습니다. <button onClick={() => {
            setData(null);
            retry(n => n + 1);
        }}>다시 시도</button></p>
        : <p role="status">랭킹을 불러오는 중…</p>;
    return { data, status };
}

export function Experience() {
    const { data, status } = useRankings();
    if (!data) return status;
    const p = data.progress;
    if (!p) return null;
    return <a className="xp-summary" href="/rankings">
        <strong>Lv.{p.level} · {p.total} XP</strong>
        <span>다음 레벨까지 {p.remaining} XP</span>
        <progress aria-label="레벨 진행률" value={p.percent} max="100" />
        <span>전체 {rank(data.overall.mine)} · 주간 {rank(data.weekly.mine)}</span>
        <strong>랭킹 보기 →</strong>
    </a>;
}

export default function Rankings() {
    const { data, status } = useRankings();
    const [weekly, setWeekly] = useState(false);
    const board = weekly ? data?.weekly : data?.overall;
    return <><Header /><main className="xp-page"><section>
        <h1>학습 랭킹</h1>
        <p>공개 문제의 첫 정답으로 얻은 XP를 기준으로 상위 100명을 표시합니다. 동점자는 공동 순위입니다.</p>
        <div className="xp-tabs">
            <button aria-pressed={!weekly} onClick={() => setWeekly(false)}>전체 랭킹</button>
            <button aria-pressed={weekly} onClick={() => setWeekly(true)}>주간 랭킹</button>
        </div>
        {!data ? status : <>
            {weekly && <p>{data.monday} 월요일 00시부터 다음 월요일 00시 전까지 (한국 시간)</p>}
            {data.progress ? <div className="xp-summary"><strong>내 순위 · {rank(board.mine)}</strong>
                <span>Lv.{data.progress.level} · {board.mine?.xp ?? 0} XP</span></div>
                : <p><a href="/login">로그인</a>하면 내 순위를 확인할 수 있어요.</p>}
            {board.leaders.length === 0 ? <p role="status">아직 XP를 획득한 학습자가 없습니다.</p> :
                <table aria-label={weekly ? "주간 랭킹" : "전체 랭킹"}>
                    <thead><tr><th>순위</th><th>닉네임</th><th>레벨</th><th>XP</th></tr></thead>
                    <tbody>{board.leaders.map((entry, index) =>
                        <tr key={index} className={entry.rank <= 3 ? "xp-top" : ""}>
                            <td>{entry.rank}위</td><td>{entry.nickname}</td>
                            <td>Lv.{entry.level}</td><td>{entry.xp}</td>
                        </tr>)}</tbody>
                </table>}
        </>}
    </section></main></>;
}
