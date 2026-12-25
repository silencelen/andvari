// Asks the app's Safari part to look at the mark, and shows what it says.
browser.runtime.sendNativeMessage("application.id", {}).then(
  (answer) => { document.getElementById("words").textContent = answer.words; },
  (error) => { document.getElementById("words").textContent = "No answer: " + error; },
);
