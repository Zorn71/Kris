const express = require("express");
const cors = require("cors");

const app = express();

app.use(cors());
app.use(express.json());

const API_KEY = process.env.FISH_API_KEY;
const VOICE_ID = "e70de8f5a493402392f79332746a40cc";

app.get("/", (req, res) => {
  res.send("Kris server is running");
});

app.post("/tts", async (req, res) => {
  try {
    if (!API_KEY) {
      return res.status(500).json({
        error: "Fish Audio API key is missing"
      });
    }

    const { text } = req.body;

    if (!text) {
      return res.status(400).json({
        error: "Text is required"
      });
    }

    const response = await fetch("https://api.fish.audio/v1/tts", {
      method: "POST",
      headers: {
        "Authorization": `Bearer ${API_KEY}`,
        "Content-Type": "application/json",
        "model": "s3-pro"
      },
      body: JSON.stringify({
        text,
        reference_id: VOICE_ID,
        format: "mp3"
      })
    });

    if (!response.ok) {
      return res.status(response.status).send(
        await response.text()
      );
    }

    const audio = Buffer.from(await response.arrayBuffer());

    res.set("Content-Type", "audio/mpeg");
    res.send(audio);

  } catch (error) {
    res.status(500).json({
      error: "Voice generation failed"
    });
  }
});

const PORT = process.env.PORT || 3000;

app.listen(PORT, () => {
  console.log(`Kris server started on port ${PORT}`);
});