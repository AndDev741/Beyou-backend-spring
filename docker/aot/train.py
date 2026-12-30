"""The traffic that teaches the JVM which classes Beyou uses (see train.sh).

It signs up, fills an account, opens every page the way a client does, talks to the assistant
and adds a book. A step that starts failing after a route changes prints a line and the build
goes on: its classes load from the jar, a little slower. Only an app that does not start, or
that nobody can sign in to, fails the build.
"""
import datetime
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

API = "http://127.0.0.1:8099/api/v1"
MANAGEMENT = "http://127.0.0.1:9091/actuator"
TODAY = datetime.date.today()


class FakeModel(BaseHTTPRequestHandler):
    """Answers like an OpenAI-compatible endpoint: chat, streamed or not, and embeddings."""

    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.body())
        head = {"id": "1", "created": 1, "model": "mock"}
        if self.path.endswith("/embeddings"):
            texts = body["input"] if isinstance(body["input"], list) else [body["input"]]
            data = [{"object": "embedding", "index": i, "embedding": [0.01] * 1024} for i in range(len(texts))]
            self.answer("application/json", json.dumps({**head, "object": "list", "data": data}))
        elif body.get("stream"):
            chunks = [{"role": "assistant", "content": word + " "} for word in "Here is a plan".split()]
            events = [{"index": 0, "delta": delta, "finish_reason": None} for delta in chunks]
            events.append({"index": 0, "delta": {}, "finish_reason": "stop"})
            lines = [json.dumps({**head, "object": "chat.completion.chunk", "choices": [e]}) for e in events]
            self.answer("text/event-stream", "".join(f"data: {line}\n\n" for line in [*lines, "[DONE]"]))
        else:
            message = {"role": "assistant", "content": '{"answer": "A tree has nodes."}'}
            choice = {"index": 0, "message": message, "finish_reason": "stop"}
            usage = {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}
            self.answer("application/json", json.dumps(
                {**head, "object": "chat.completion", "choices": [choice], "usage": usage}))

    def body(self):
        """The backend sends embeddings chunked, which http.server leaves to us."""
        if self.headers.get("transfer-encoding") != "chunked":
            return self.rfile.read(int(self.headers["content-length"]))
        parts = []
        while size := int(self.rfile.readline(), 16):
            parts.append(self.rfile.read(size))
            self.rfile.readline()
        self.rfile.readline()
        return b"".join(parts)

    def answer(self, content_type, text):
        payload = text.encode()
        self.send_response(200)
        self.send_header("content-type", content_type)
        self.send_header("content-length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


token = None


def call(method, path, body=None, *, expect=True, raw=None, content_type="application/json"):
    """Returns (json or None, headers). Prints a line when a step that should work does not."""
    data = raw if raw is not None else None if body is None else json.dumps(body).encode()
    headers = {"Content-Type": content_type}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(API + path, method=method, data=data, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            text, answered = response.read(), response.headers
    except urllib.error.HTTPError as refused:
        if expect:
            print(f"  {method} {path}: {refused.code} {refused.read()[:200]!r}")
        return None, refused.headers
    except OSError as failed:
        print(f"  {method} {path}: {failed}")
        return None, {}
    try:
        return json.loads(text), answered
    except ValueError:
        return None, answered


def wait_until_up(pid):
    deadline = time.time() + 300
    while time.time() < deadline:
        try:
            os.kill(pid, 0)
            urllib.request.urlopen(f"{MANAGEMENT}/health/liveness", timeout=2)
            return
        except ProcessLookupError:
            sys.exit("the app stopped before it was up")
        except OSError:
            time.sleep(0.5)
    sys.exit("the app was not up after five minutes")


def sign_in():
    global token
    who = {"email": "training@example.com", "password": "Training-Run-2026"}
    call("POST", "/auth/register", {**who, "name": "Training", "timezone": "Europe/Lisbon", "language": "en"})
    _, headers = call("POST", "/auth/login", who)
    token = headers.get("X-Access-Token")
    if not token:
        sys.exit("could not sign in, so no page of the app would be trained")


def first_id(path):
    rows, _ = call("GET", path)
    return rows[0]["id"] if rows else str(uuid.uuid4())


def fill_the_account():
    look = {"iconId": "FaHeart", "description": "d"}
    call("POST", "/category", {"name": "Health", "icon": "FaHeart", "description": "d", "experience": "BEGINNER"})
    category = first_id("/category")
    call("POST", "/habit", {**look, "name": "Read", "motivationalPhrase": "go", "importance": 3, "dificulty": 3,
                            "categoriesId": [category], "experience": "BEGINNER"})
    habit = first_id("/habit")
    call("POST", "/task", {**look, "name": "Laundry", "importance": 3, "difficulty": 3,
                           "categoriesId": [category], "oneTimeTask": False})
    call("POST", "/goal", {**look, "name": "Run", "motivation": "m", "targetValue": 10, "unit": "km",
                           "currentValue": 0, "categoriesId": [category], "startDate": str(TODAY),
                           "endDate": str(TODAY + datetime.timedelta(days=60)), "status": "IN_PROGRESS",
                           "term": "SHORT_TERM"})
    call("PUT", "/goal/increase", {"goalId": first_id("/goal"), "value": 1})
    section = {"name": "Morning", "iconId": "FaHeart", "startTime": "08:00", "endTime": "12:00",
               "favorite": False, "taskGroup": [], "habitGroup": [{"habitId": habit, "startTime": "08:00"}]}
    call("POST", "/routine", {"name": "Weekday", "iconId": "FaHeart", "type": "DAILY", "routineSections": [section]})
    routine = first_id("/routine")
    days = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
    call("POST", "/schedule", {"routineId": routine, "days": days})
    today, _ = call("GET", "/routine/today")
    try:
        group = today["routineSections"][0]["habitGroup"][0]["id"]
        call("POST", "/routine/check", {"routineId": routine, "date": str(TODAY),
                                        "habitGroupDTO": {"habitGroupId": group, "startTime": "08:00"}})
    except (TypeError, KeyError, IndexError):
        print("  no routine to check an item of")
    call("POST", "/quick-notes", {"text": "hi", "color": "YELLOW", "x": 1, "y": 1})


def small_pdf():
    pages, objects = 3, ["<< /Type /Catalog /Pages 2 0 R >>"]
    kids = " ".join(f"{4 + 2 * i} 0 R" for i in range(pages))
    objects.append(f"<< /Type /Pages /Kids [{kids}] /Count {pages} >>")
    objects.append("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    for i in range(pages):
        text = f"BT /F1 12 Tf 72 720 Td (Page {i + 1} of a small book about trees.) Tj ET"
        objects.append("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                       f"/Resources << /Font << /F1 3 0 R >> >> /Contents {5 + 2 * i} 0 R >>")
        objects.append(f"<< /Length {len(text)} >>\nstream\n{text}\nendstream")
    out, offsets = "%PDF-1.4\n", []
    for number, content in enumerate(objects, 1):
        offsets.append(len(out))
        out += f"{number} 0 obj\n{content}\nendobj\n"
    table = "".join(f"{offset:010d} 00000 n \n" for offset in offsets)
    return (f"{out}xref\n0 {len(objects) + 1}\n0000000000 65535 f \n{table}"
            f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{len(out)}\n%%EOF\n").encode()


def study():
    topic, _ = call("POST", "/notebook/topics", {"title": "Algorithms"})
    page = (topic or {}).get("id")
    if not page:
        return
    boundary = uuid.uuid4().hex
    book = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="book.pdf"\r\n'
            "Content-Type: application/pdf\r\n\r\n").encode() + small_pdf() + f"\r\n--{boundary}--\r\n".encode()
    call("POST", f"/notebook/pages/{page}/sources/pdf", raw=book,
         content_type=f"multipart/form-data; boundary={boundary}")
    call("POST", f"/notebook/pages/{page}/sources/text", {"title": "Notes", "text": "A tree has nodes. " * 40})
    call("PUT", f"/notebook/pages/{page}/content", {"content": "[]"}, expect=False)
    call("POST", f"/notebook/pages/{page}/cards", {"front": "What is a tree?", "back": "Nodes and edges"})
    time.sleep(4)  # the sources are read in the background
    call("POST", f"/notebook/ai/pages/{page}/chat", {"message": "What is a tree?"})
    for path in ("", "/board", "/cards", "/sources", "/study"):
        call("GET", f"/notebook/pages/{page}{path}")


def ask_the_assistant():
    chat, _ = call("POST", "/ai/agent/chats", {"title": "Training"})
    if chat:
        call("POST", f"/ai/agent/chats/{chat['id']}/stream",
             {"userInput": "Plan my week", "currentPage": "dashboard"})
    # The fake model's answer does not parse as an overview, so this one may be refused.
    call("POST", "/second-brain/insight/refresh", expect=False)


def open_every_page():
    """Every GET with no id in its path, from openapi.json, so a new page is picked up by itself."""
    known = {"date": TODAY, "from": TODAY - datetime.timedelta(days=20), "to": TODAY, "q": "beyou"}
    routes = json.loads(Path(__file__).with_name("openapi.json").read_text())["paths"]
    for path, methods in routes.items():
        if "get" not in methods or "{" in path or path == "/mcp":
            continue
        asked = [p["name"] for p in methods["get"].get("parameters", []) if p["in"] == "query"]
        query = "&".join(f"{name}={known[name]}" for name in asked if name in known)
        call("GET", f"{path}?{query}" if query else path, expect=False)


def main():
    started = time.time()
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", 8000), FakeModel).serve_forever, daemon=True).start()
    wait_until_up(int(sys.argv[1]))
    print(f"up after {time.time() - started:.0f}s")
    sign_in()
    fill_the_account()
    study()
    ask_the_assistant()
    open_every_page()
    open_every_page()  # the second time through the caches
    urllib.request.urlopen(f"{MANAGEMENT}/prometheus", timeout=10).read()
    print(f"trained in {time.time() - started:.0f}s")


main()
