// Accept only application routes. Reconstruct the destination from parsed components.
export function returnPath(value) {
    if (!value?.startsWith("/") || value.startsWith("//") || value.includes("\\") || Array.from(value).some(c => c.charCodeAt(0) < 32)) return "/";
    const url = new URL(value, location.origin);
    if (url.origin !== location.origin || url.pathname.startsWith("//") ||
        !/^\/(?:rankings|learning|review|mypage|problems(?:\/\d+)?|admin\/problems|qna(?:\/(?:write|\d+(?:\/edit)?))?)?\/?$/.test(url.pathname)) return "/";
    return url.pathname + url.search + url.hash;
}

export function loginPath() {
    const path = returnPath(location.pathname + location.search + location.hash);
    return path === "/" ? "/login" : "/login?returnTo=" + encodeURIComponent(path);
}
