#!/usr/bin/env python3
"""Publish this plugin to Hangar (hangar.papermc.io).

Reads .github/hangar/project.json, builds nothing itself: the workflow builds
the jar first. Creates the Hangar project if it does not exist yet, uploads the
built version if Hangar does not have it, and sends a new project for review.
The API key comes from the HANGAR_TOKEN secret and is never printed.
"""
import glob, json, os, re, sys, time, uuid, zipfile, urllib.request, urllib.error

API = "https://hangar.papermc.io"
UA = "rexsystems-hangar-publisher"
HERE = os.path.dirname(os.path.abspath(__file__))
CFG = json.load(open(os.path.join(HERE, "project.json")))
REPO = os.environ.get("GITHUB_REPOSITORY", CFG.get("repo", ""))
TOKEN = None


def call(method, path, body=None, ctype=None, auth=True, ok=(200, 201, 204)):
    data = body
    headers = {"User-Agent": UA, "Accept": "application/json"}
    if isinstance(body, (dict, list)):
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    elif ctype:
        headers["Content-Type"] = ctype
    if auth and TOKEN:
        headers["Authorization"] = TOKEN
    req = urllib.request.Request(API + path, data=data, method=method, headers=headers)
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                raw = r.read().decode() or ""
                return r.status, raw
        except urllib.error.HTTPError as e:
            raw = e.read().decode(errors="replace")
            if e.code in (429, 502, 503, 504) and attempt < 2:
                time.sleep(15 * (attempt + 1)); continue
            return e.code, raw
    return 0, ""


def multipart(parts):
    """parts: list of (name, filename or None, content_type, bytes)"""
    b = "----rex" + uuid.uuid4().hex
    out = bytearray()
    for name, fname, ctype, data in parts:
        out += f"--{b}\r\n".encode()
        disp = f'form-data; name="{name}"' + (f'; filename="{fname}"' if fname else "")
        out += f"Content-Disposition: {disp}\r\nContent-Type: {ctype}\r\n\r\n".encode()
        out += data + b"\r\n"
    out += f"--{b}--\r\n".encode()
    return bytes(out), f"multipart/form-data; boundary={b}"


def die(msg):
    print("::error::" + msg); sys.exit(1)


def authenticate():
    global TOKEN
    key = os.environ.get("HANGAR_TOKEN", "")
    if not key:
        die("HANGAR_TOKEN is not available to this repository")
    s, raw = call("POST", "/api/v1/authenticate?apiKey=" + urllib.request.quote(key), auth=False)
    if s != 200:
        die(f"Hangar refused the API key ({s})")
    TOKEN = json.loads(raw)["token"]
    print("::add-mask::" + TOKEN)


def find_jars():
    found = []
    for spec in CFG["files"]:
        hits = [p for p in sorted(glob.glob(spec["glob"])) if not re.search(r"(original-|-sources|-javadoc)", os.path.basename(p))]
        if not hits:
            die("No jar matches " + spec["glob"])
        found.append((hits[0], spec["platforms"]))
    return found


def jar_version(path):
    with zipfile.ZipFile(path) as z:
        for name in ("paper-plugin.yml", "plugin.yml", "bungee.yml", "velocity-plugin.json"):
            if name in z.namelist():
                text = z.read(name).decode(errors="replace")
                if name.endswith(".json"):
                    return json.loads(text).get("version")
                m = re.search(r"^version:\s*['\"]?([^'\"\s]+)", text, re.M)
                if m:
                    return m.group(1)
    return None


def platform_versions(platform, minimum):
    s, raw = call("GET", f"/api/v1/platforms/{platform}/versions", auth=False)
    if s != 200:
        die(f"Could not read {platform} versions ({s})")
    def key(v):
        return tuple(int(x) for x in re.findall(r"\d+", v))
    out = []
    for group in json.loads(raw):
        for v in (group.get("subVersions") or [group["version"]]):
            if key(v) >= key(minimum):
                out.append(v)
    return sorted(set(out), key=key)


def page_content():
    readme = open("README.md", encoding="utf-8").read() if os.path.exists("README.md") else CFG["description"]
    raw = f"https://raw.githubusercontent.com/{REPO}/main/"
    # make relative images and links absolute so they show on Hangar
    readme = re.sub(r'(src=")(?!https?://|#)([^"]+)"', lambda m: f'{m.group(1)}{raw}{m.group(2).lstrip("./")}"', readme)
    readme = re.sub(r'(!\[[^\]]*\]\()(?!https?://|#)([^)\s]+)', lambda m: m.group(1) + raw + m.group(2).lstrip("./"), readme)
    readme = re.sub(r'(?<!!)(\[[^\]]*\]\()(?!https?://|#|mailto:)([^)\s]+)', lambda m: m.group(1) + f"https://github.com/{REPO}/blob/main/" + m.group(2).lstrip("./"), readme)
    footer = (
        "\n\n---\n\n"
        f"**Source code:** [github.com/{REPO}](https://github.com/{REPO}), licensed under AGPL-3.0. "
        f"Bugs and ideas go to the [issue tracker](https://github.com/{REPO}/issues).\n\n"
        "**How it's made:** RexSystems builds this plugin with the help of AI coding tools.\n"
    )
    return readme.rstrip() + footer


def settings():
    links = [{"id": 0, "type": "top", "title": "", "links": [
        {"id": 0, "name": "Source", "url": f"https://github.com/{REPO}"},
        {"id": 1, "name": "Issues", "url": f"https://github.com/{REPO}/issues"},
    ]}]
    return {
        "links": links,
        "tags": CFG.get("tags", []),
        "license": {"type": "AGPL", "name": None, "url": f"https://github.com/{REPO}/blob/main/LICENSE"},
        "keywords": [k for k in CFG.get("keywords", []) if len(k) >= 3][:5],
        "sponsors": None,
        "unlisted": False,
        "donation": {"enable": False, "subject": ""},
    }


def get_project(owner):
    # the public API hides projects that are not approved yet, so ask the
    # internal one too (it shows the owner their own new projects)
    for path in (f"/api/v1/projects/{owner}/{CFG['name']}", f"/api/internal/projects/project/{CFG['name']}"):
        s, raw = call("GET", path)
        if s == 200:
            p = json.loads(raw)
            if p.get("namespace", {}).get("owner", "").lower() == owner.lower():
                return p
    return None


def create_project(owner_id):
    form = {
        "ownerId": owner_id,
        "name": CFG["name"],
        "description": CFG["description"],
        "category": CFG["category"],
        "pageContent": page_content(),
        "avatarUrl": None,
        "settings": settings(),
    }
    s, raw = call("POST", "/api/internal/projects/create", form)
    if s in (401, 403):
        print(f"::warning::The Hangar key may not create projects yet ({s}). Nothing was published.")
        sys.exit(0)
    if s not in (200, 201):
        die(f"Hangar did not create {CFG['name']} ({s}): {raw[:400]}")
    print(f"Created project {CFG['name']}")


def save_icon(slug):
    icon = next((p for p in (os.path.join(HERE, "icon.png"), os.path.join(HERE, "..", "icon.png")) if os.path.exists(p)), None)
    if not icon:
        print("No icon file, skipping icon"); return
    body, ctype = multipart([("projectIcon", "icon.png", "image/png", open(icon, "rb").read())])
    s, raw = call("POST", f"/api/internal/projects/project/{slug}/saveIcon", body, ctype)
    print(f"Icon: {s}" + ("" if s in (200, 204) else f" {raw[:200]}"))


def upload(owner, slug, version, jars):
    s, _ = call("GET", f"/api/v1/projects/{owner}/{slug}/versions/{version}")
    if s == 200:
        print(f"Hangar already has {slug} {version}"); return False
    platform_deps, plugin_deps, files, parts = {}, {}, [], []
    for path, platforms in jars:
        files.append({"platforms": platforms, "externalUrl": None})
        parts.append(("files", os.path.basename(path), "application/java-archive", open(path, "rb").read()))
        for p in platforms:
            platform_deps[p] = platform_versions(p, CFG["min_versions"][p])
            plugin_deps[p] = []
    meta = {
        "version": version,
        "channel": "Release",
        "description": CFG.get("changelog") or f"{CFG['name']} {version}.",
        "files": files,
        "platformDependencies": platform_deps,
        "pluginDependencies": plugin_deps,
    }
    body, ctype = multipart([("versionUpload", None, "application/json", json.dumps(meta).encode())] + parts)
    s, raw = call("POST", f"/api/v1/projects/{owner}/{slug}/upload", body, ctype)
    if s not in (200, 201):
        die(f"Hangar refused {slug} {version} ({s}): {raw[:400]}")
    print(f"Uploaded {slug} {version}: {raw[:200]}")
    return True


def main():
    authenticate()
    s, raw = call("GET", "/api/internal/users/@me")
    if s != 200:
        die(f"Could not read the Hangar account ({s})")
    me = json.loads(raw)
    owner, owner_id = me["name"], me["id"]
    jars = find_jars()
    version = jar_version(jars[0][0])
    if not version:
        die("Could not read the version from the jar")
    project = get_project(owner)
    created = False
    if project is None:
        if os.environ.get("HANGAR_CREATE", "false") != "true":
            print(f"{CFG['name']} is not on Hangar yet and creating is off for this run"); return
        create_project(owner_id)
        created = True
        for _ in range(6):
            project = get_project(owner)
            if project: break
            time.sleep(10)
        if project is None:
            die("Project was created but cannot be read back")
    slug = project["namespace"]["slug"]
    if created or project.get("visibility") == "new":
        save_icon(slug)
    upload(owner, slug, version, jars)
    project = get_project(owner)
    vis = project.get("visibility")
    print(f"Visibility: {vis}")
    if vis == "new":
        s, raw = call("POST", f"/api/internal/projects/visibility/{project['id']}/sendforapproval")
        print(f"Sent for review: {s}" + ("" if s in (200, 204) else f" {raw[:200]}"))
    url = f"{API}/{owner}/{slug}"
    print(f"Hangar page: {url}")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
            f.write(f"{CFG['name']} {version} on Hangar: {url} (visibility: {vis})\n")


if __name__ == "__main__":
    main()
