// The signed-in person's own account page: the name and the job title they chose. Nothing else about the account is edited here.
import { account } from "./api.js";
import { h, explain, problem, note, loading } from "./ui.js";

/** `saved(name)` is called after a successful save so the frame (account button, greeting) can follow. */
export async function accountPage(into, email, saved) {
  into.replaceChildren(h("h1", { text: "Account" }), loading("your account"));
  const p = await account.get();
  const name = h("input", { id: "acc-name", maxlength: "80", autocomplete: "name", value: p.display_name || "", "data-testid": "account-name" });
  const job = h("input", { id: "acc-job", maxlength: "80", autocomplete: "organization-title", value: p.job_title || "", "data-testid": "account-job" });
  const msg = h("div");
  const save = h("button", { type: "submit", "data-testid": "account-save", text: "Save" });
  const form = h("form", { class: "card narrow", "data-testid": "account-form", onsubmit: async (ev) => {
    ev.preventDefault(); save.disabled = true; msg.replaceChildren();
    try {
      const r = await account.update(name.value);
      name.value = r.display_name || "";
      saved(r.display_name || null);
      const note2 = [h("p", { role: "status", "data-testid": "account-saved", text: r.display_name ? "Name saved." : "Name cleared. Your email address is used again." })];
      if (job.value.trim() !== (p.job_title || "")) { const j = await account.setJobTitle(job.value); p.job_title = j.job_title || null; job.value = j.job_title || ""; note2.push(h("p", { role: "status", "data-testid": "account-job-saved", text: j.job_title ? "Job title saved." : "Job title cleared." })); }
      msg.replaceChildren(...note2);
    } catch (e) { msg.replaceChildren(problem(explain(e))); }
    save.disabled = false;
  } },
    h("p", {}, h("strong", { text: "Email: " }), h("span", { "data-testid": "account-email", text: p.email || email })),
    h("label", { for: "acc-name", text: "Your name" }), name,
    h("label", { for: "acc-job", text: "Your job title" }), job, note("Optional, for example \"Product Designer\". Shown under your name in member lists and when someone assigns you a task."),
    note("Shown to the people who can already see you in a workspace (for example next to your email in member lists), and in your greeting. Leave it empty to use your email address."),
    save, msg);
  into.replaceChildren(h("h1", { text: "Account" }), form);
}
