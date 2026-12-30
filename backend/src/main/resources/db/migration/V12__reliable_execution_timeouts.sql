-- Upgrade legacy 60-second agent timeout defaults to 300 seconds (5 minutes)
-- so local Ollama inference is not killed mid-generation on CPU hardware.
UPDATE agents SET timeout_seconds = 300 WHERE timeout_seconds = 60;
