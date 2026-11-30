-- Maksdato fra Spleis. MaksdatoBackfill fyller inn eksisterende rader, og kolonnene blir NOT NULL når den er ferdig.
ALTER TABLE gjenstående_sykedager ADD COLUMN maksdato DATE;
ALTER TABLE tbdUtbetaling_Utbetaling ADD COLUMN maksdato DATE;

-- Fremdrift for MaksdatoBackfill, som fyller maksdato fra tbdUtbetaling_Melding i bakgrunnen.
CREATE TABLE maksdato_backfill(
    id        BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (id),
    ferdig    BOOLEAN NOT NULL,
    siste_id  BIGINT NOT NULL
);
INSERT INTO maksdato_backfill(ferdig, siste_id) VALUES (false, 0);
