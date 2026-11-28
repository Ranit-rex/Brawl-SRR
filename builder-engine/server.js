import express from "express";
import multer from "multer";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import crypto from "node:crypto";
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const app = express();
const PORT = Number(process.env.PORT || 10000);
const DATA = process.env.DATA_DIR || "/var/data";
const JOBS_FILE = path.join(DATA, "jobs.json");
const UPLOADS = path.join(DATA, "uploads");
const OUTPUTS = path.join(DATA, "outputs");
const LOGS = path.join(DATA, "logs");
const API_KEY = process.env.BUILDER_API_KEY || "";
const MAX_UPLOAD = 250 * 1024 * 1024;
for (const dir of [DATA, UPLOADS, OUTPUTS, LOGS]) fs.mkdirSync(dir, { recursive: true });

const readJobs = () => {
  try { return JSON.parse(fs.readFileSync(JOBS_FILE, "utf8")); } catch { return []; }
};
let jobs = readJobs();
let queue = Promise.resolve();
const persist = () => fs.writeFileSync(JOBS_FILE, JSON.stringify(jobs, null, 2));
const publicJob = j => ({
  id: j.id, number: j.number, title: j.title, status: j.status,
  conclusion: j.conclusion, createdAt: j.createdAt, updatedAt: j.updatedAt,
  sourceRepo: j.sourceRepo, sourceRef: j.sourceRef
});
const auth = (req, res, next) => {
  if (!API_KEY || req.get("x-builder-key") !== API_KEY) return res.status(401).json({ error: "Invalid build engine key." });
  next();
};
const upload = multer({
  dest: UPLOADS,
  limits: { fileSize: MAX_UPLOAD, files: 1 },
  fileFilter: (_req, file, cb) => cb(null, /\.zip$/i.test(file.originalname))
});

app.get("/health", (_req, res) => res.json({ ok: true, service: "Brawl SSR Build Engine", queued: jobs.filter(j => j.status === "queued").length, running: jobs.some(j => j.status === "in_progress") }));
app.use("/api", auth);
app.get("/api/builds", (_req, res) => res.json({ builds: jobs.slice().sort((a,b) => b.createdAt.localeCompare(a.createdAt)).map(publicJob) }));
app.post("/api/builds", upload.single("source"), (req, res) => {
  if (!req.file) return res.status(400).json({ error: "Choose a project ZIP file." });
  const id = crypto.randomUUID();
  const now = new Date().toISOString();
  const job = {
    id, number: jobs.length + 1, title: req.file.originalname,
    sourceRepo: req.file.originalname, sourceRef: "uploaded ZIP",
    status: "queued", conclusion: null, createdAt: now, updatedAt: now,
    uploadPath: req.file.path, logPath: path.join(LOGS, id + ".log"),
    apkPath: null
  };
  jobs.unshift(job);
  persist();
  queue = queue.then(() => runBuild(job)).catch(err => console.error("Queue failure", err));
  res.status(202).json(publicJob(job));
});
app.get("/api/builds/:id/logs", (req, res) => {
  const job = jobs.find(j => j.id === req.params.id);
  if (!job) return res.status(404).json({ error: "Build not found." });
  res.type("text/plain").send(fs.existsSync(job.logPath) ? fs.readFileSync(job.logPath, "utf8").slice(-40000) : "Build is queued; logs will appear when it starts.");
});
app.get("/api/builds/:id/apk", (req, res) => {
  const job = jobs.find(j => j.id === req.params.id);
  if (!job || job.status !== "completed" || !job.apkPath || !fs.existsSync(job.apkPath)) return res.status(404).json({ error: "APK is not ready." });
  res.download(job.apkPath, path.basename(job.apkPath));
});

function log(job, line) {
  fs.appendFileSync(job.logPath, line.endsWith("\n") ? line : line + "\n");
}
function execute(command, args, cwd, job) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { cwd, env: { ...process.env, ANDROID_HOME: process.env.ANDROID_HOME || "/opt/android-sdk", ANDROID_SDK_ROOT: process.env.ANDROID_HOME || "/opt/android-sdk" } });
    child.stdout.on("data", d => log(job, d.toString()));
    child.stderr.on("data", d => log(job, d.toString()));
    child.on("error", reject);
    child.on("close", code => code === 0 ? resolve() : reject(new Error(command + " exited with code " + code)));
  });
}
async function runBuild(job) {
  job.status = "in_progress"; job.updatedAt = new Date().toISOString(); persist();
  log(job, "BRAWL SSR BUILD ENGINE");
  log(job, "Preparing uploaded Android project…");
  const work = fs.mkdtempSync(path.join(os.tmpdir(), "brawl-build-"));
  try {
    await execute("unzip", ["-q", job.uploadPath, "-d", work], work, job);
    let root = work;
    if (!fs.existsSync(path.join(root, "settings.gradle")) && !fs.existsSync(path.join(root, "settings.gradle.kts"))) {
      const dirs = fs.readdirSync(work, { withFileTypes: true }).filter(d => d.isDirectory());
      const nested = dirs.map(d => path.join(work, d.name)).find(d => fs.existsSync(path.join(d, "settings.gradle")) || fs.existsSync(path.join(d, "settings.gradle.kts")));
      if (nested) root = nested;
    }
    const wrapper = path.join(root, "gradlew");
    if (!fs.existsSync(wrapper)) throw new Error("Project ZIP must include gradlew and gradle/wrapper.");
    fs.chmodSync(wrapper, 0o755);
    log(job, "Gradle project detected. Running assembleDebug…");
    await execute("./gradlew", ["--no-daemon", "--stacktrace", "assembleDebug"], root, job);
    const apkFiles = [];
    const walk = dir => {
      for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) walk(full);
        else if (/\.apk$/i.test(entry.name) && full.includes(path.join("build", "outputs", "apk"))) apkFiles.push(full);
      }
    };
    walk(root);
    if (!apkFiles.length) throw new Error("Gradle finished but no APK was found under build/outputs/apk.");
    const chosen = apkFiles.find(p => p.includes(path.join("debug", ""))) || apkFiles[0];
    const finalPath = path.join(OUTPUTS, job.id + "-" + path.basename(chosen));
    fs.copyFileSync(chosen, finalPath);
    job.apkPath = finalPath;
    job.status = "completed"; job.conclusion = "success";
    log(job, "BUILD SUCCESS — APK stored in Brawl SSR Build Engine.");
  } catch (err) {
    job.status = "completed"; job.conclusion = "failure";
    log(job, "BUILD FAILED: " + (err?.stack || err?.message || String(err)));
  } finally {
    job.updatedAt = new Date().toISOString();
    persist();
    try { fs.rmSync(work, { recursive: true, force: true }); } catch {}
    try { fs.unlinkSync(job.uploadPath); } catch {}
  }
}

app.use((err, _req, res, _next) => {
  const status = err instanceof multer.MulterError ? 413 : 400;
  res.status(status).json({ error: err.message || "Upload failed." });
});
app.listen(PORT, "0.0.0.0", () => console.log("Brawl SSR Build Engine listening on " + PORT));
