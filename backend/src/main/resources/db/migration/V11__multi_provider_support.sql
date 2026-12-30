-- Expand supported LLM providers to include Groq, DeepSeek, and OpenRouter.
ALTER TABLE model_connections DROP CONSTRAINT IF EXISTS ck_model_connections_provider;
ALTER TABLE model_connections
    ADD CONSTRAINT ck_model_connections_provider
    CHECK (provider IN ('ollama', 'groq', 'openai', 'deepseek', 'openrouter', 'gemini'));

ALTER TABLE agents DROP CONSTRAINT IF EXISTS ck_agents_provider;
ALTER TABLE agents
    ADD CONSTRAINT ck_agents_provider
    CHECK (provider IN ('ollama', 'groq', 'openai', 'deepseek', 'openrouter', 'gemini'));
