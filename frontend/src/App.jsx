import { lazy, Suspense } from "react";
import Home from "./pages/Home.jsx";

const Rankings = lazy(() => import("./pages/Rankings.jsx"));
const Problems = lazy(() => import("./pages/Problems.jsx"));
const ProblemSolve = lazy(() => import("./pages/ProblemSolve.jsx"));
const AuthPage = lazy(() => import("./pages/AuthPage.jsx"));
const MyPage = lazy(() => import("./pages/MyPage.jsx"));
const Learning = lazy(() => import("./pages/Learning.jsx"));
const AdminProblems = lazy(() => import("./pages/AdminProblems.jsx"));
const ReviewPage = lazy(() => import("./pages/ReviewPage.jsx"));
const QnaPage = lazy(() => import("./pages/QnaPage.jsx"));

function App() {
  return (
    <Suspense fallback={<main role="status">화면을 불러오는 중입니다…</main>}>
      <Page />
    </Suspense>
  );
}

function Page() {
  const path =
    window.location.pathname.replace(/\/+$/, "") || "/";

  if (path === "/rankings") return <Rankings />;

  if (path === "/login") {
    return <AuthPage mode="login" />;
  }

  if (path === "/signup") {
    return <AuthPage mode="signup" />;
  }

  if (path === "/admin/problems") {
    return <AdminProblems />;
  }

  if (path === "/review") {
    return <ReviewPage />;
  }

  if (path === "/problems") {
    return <Problems />;
  }

  if (/^\/problems\/[^/]+$/.test(path)) {
    // Each problem owns its editor, debounced saves and AI session.
    return <ProblemSolve key={path} />;
  }

  if (path === "/learning") {
    return <Learning />;
  }

  if (path === "/mypage") {
    return <MyPage />;
  }

  if (path === "/qna" || path.startsWith("/qna/")) {
    return <QnaPage />;
  }
  return <Home />;
}

export default App;