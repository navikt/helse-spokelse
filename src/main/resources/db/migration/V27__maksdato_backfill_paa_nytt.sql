-- tbd.utbetaling har maksdato i foreløpigBeregnetSluttPåSykepenger, ikke i maksdato. Backfillen kjøres på nytt med riktig felt.
UPDATE maksdato_backfill SET ferdig = false, siste_id = 0;
