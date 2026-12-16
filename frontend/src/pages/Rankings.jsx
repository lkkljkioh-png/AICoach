import { useEffect, useState } from "react";
import { ArrowRight, CalendarDays, ChartNoAxesColumn, CircleAlert, Medal, Trophy } from "lucide-react";
import Header from "../components/Header.jsx";
import { loginPath } from "../api/loginPath.js";
import "../styles/Problems.css";
import "../styles/Rankings.css";

const rank = entry => entry ? `${entry.rank}위` : "순위 없음";
const weeklyTab = () => new URLSearchParams(location.search).get("period") === "weekly";

function useRankings() {
    const [data, setData] = useState(null);
    const [attempt, retry] = useState(0);
    useEffect(() => {
        const controller = new AbortController();
        async function load() {
            try {
                const response = await fetch("http://localhost:8080/api/rankings", {
                    credentials: "include", signal: controller.signal
                });
                if (!response.ok) throw Error();
                const value = await response.json();
                if (!controller.signal.aborted) setData(value);
            } catch {
                if (!controller.signal.aborted) setData(false);
            }
        }
        const timer = setTimeout(load, 0);
        return () => { clearTimeout(timer); controller.abort(); };
    }, [attempt]);
    const status = data === false
        ? <div role="alert" className="xp-feedback">
            <CircleAlert size={20}/> 랭킹을 불러오지 못했습니다.
            <button onClick={() => { setData(null); retry(n => n + 1); }}>다시 시도</button>
        </div>
        : <div role="status" className="xp-placeholder">
            랭킹을 불러오는 중…
            {[1, 2, 3, 4].map(i => <i key={i} aria-hidden="true" />)}
        </div>;
    return { data, status };
}

function Meter({ progress }) {
    return <div className="xp-meter">
        <span>다음 레벨까지 <b>{progress.remaining} XP</b></span>
        <progress aria-label="레벨 진행률" value={progress.percent} max="100" />
    </div>;
}

export function Experience() {
    const { data, status } = useRankings();
    if (!data) return status;
    const p = data.progress;
    if (!p) return null;
    return <a className="xp-summary" href="/rankings">
        <div className="xp-level"><ChartNoAxesColumn aria-hidden="true"/>
            <div><small>현재 레벨 · 누적 XP</small><strong>Lv.{p.level} · {p.total} XP</strong></div>
        </div>
        <Meter progress={p}/>
        <div className="xp-places">
            <span>전체 <b>{rank(data.overall.mine)}</b></span>
            <span>주간 <b>{rank(data.weekly.mine)}</b></span>
        </div>
        <span className="xp-link">랭킹 보기 <ArrowRight size={16}/></span>
    </a>;
}

function Period({ monday }) {
    const end = new Date(monday + "T00:00:00Z");
    end.setUTCDate(end.getUTCDate() + 6);
    return <span className="xp-dates"><CalendarDays size={16}/>{monday} ~ {end.toISOString().slice(0,10)} (한국 시간)</span>;
}

function RankSummary({ data, board, weekly }) {
    if (!data.progress) return <div className="xp-invite">
        <Trophy size={20}/>로그인하면 내 순위와 레벨을 확인할 수 있어요.
        <a className="xp-link" href={loginPath()}>로그인 <ArrowRight size={16}/></a>
    </div>;
    const p = data.progress;
    return <section className="xp-summary" aria-label="내 랭킹">
        <div className="xp-level"><Trophy aria-hidden="true"/>
            <div><small>{weekly ? "주간" : "전체"} 랭킹</small><strong>내 순위 · {rank(board.mine)}</strong></div>
        </div>
        <div><small>{weekly ? "현재 레벨 · 이번 주 XP" : "현재 레벨 · 누적 XP"}</small>
            <strong>Lv.{p.level} · {weekly ? board.mine?.xp ?? 0 : p.total} XP</strong>
        </div>
        <Meter progress={p}/>
    </section>;
}

function Leaders({ board, weekly, signedIn }) {
    if (!board.leaders.length) return <section className="xp-empty" role="status">
        <Trophy size={28}/><h2>아직 XP를 획득한 학습자가 없습니다.</h2>
        <p>{signedIn ? "공개 문제를 처음 맞히고 순위에 올라보세요." : "로그인 후 공개 문제를 풀면 순위에 참여할 수 있어요."}</p>
        <a className="xp-link" href="/problems">문제 풀러 가기 <ArrowRight size={16}/></a>
    </section>;
    return <>
        <section aria-label="상위 학습자" className="xp-podium">
            {board.leaders.slice(0, 3).map((entry, i) =>
                <div key={i} data-place={entry.rank}>
                    <span className="xp-medal"><Medal size={19}/>{entry.rank}위</span>
                    <strong className="xp-name">{entry.nickname}</strong>
                    <b>{entry.xp} XP</b>
                </div>)}
        </section>
        <div className="xp-sheet">
            <table aria-label={weekly ? "주간 랭킹" : "전체 랭킹"}>
                <thead><tr><th>순위</th><th>닉네임</th><th>레벨</th><th>XP</th></tr></thead>
                <tbody>{board.leaders.map((entry, i) =>
                    <tr key={i} className={entry.rank <= 3 ? "xp-top" : ""} data-mine={entry.isMe === true}>
                        <td>{entry.rank}위</td>
                        <td><div className="xp-handle"><span className="xp-name">{entry.nickname}</span>
                            {entry.isMe && <span className="xp-me">나</span>}</div></td>
                        <td>Lv.{entry.level}</td><td>{entry.xp}</td>
                    </tr>)}</tbody>
            </table>
        </div>
    </>;
}

export default function Rankings() {
    const { data, status } = useRankings();
    const [weekly, setWeekly] = useState(weeklyTab);
    useEffect(() => {
        const restore = () => setWeekly(weeklyTab());
        window.addEventListener("popstate", restore);
        return () => window.removeEventListener("popstate", restore);
    }, []);
    function select(next) {
        if (next === weekly) return;
        const url = new URL(location.href);
        if (next) url.searchParams.set("period", "weekly");
        else url.searchParams.delete("period");
        history.pushState(null, "", url);
        setWeekly(next);
    }
    const board = weekly ? data?.weekly : data?.overall;
    return <><Header /><main className="problems-page xp-page"><div className="problems-container">
        <span className="problems-eyebrow">LEADERBOARD</span>
        <div className="problems-heading"><div>
            <h1>학습 랭킹</h1>
            <p>공개 문제의 첫 정답으로 얻은 XP를 기준으로 상위 100명을 표시합니다. 동점자는 공동 순위입니다.</p>
        </div></div>
        <div className="xp-toolbar">
            <div className="xp-tabs" role="group" aria-label="랭킹 기간">
                <button aria-pressed={!weekly} onClick={() => select(false)}>전체 랭킹</button>
                <button aria-pressed={weekly} onClick={() => select(true)}>주간 랭킹</button>
            </div>
            {weekly && data && <Period monday={data.monday}/>}
        </div>
        {!data ? status : <>
            <RankSummary data={data} board={board} weekly={weekly}/>
            <Leaders board={board} weekly={weekly} signedIn={!!data.progress}/>
        </>}
    </div></main></>;
}
