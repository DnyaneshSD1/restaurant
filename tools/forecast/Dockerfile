# The nightly forecasting job. Runs as an unprivileged user and logs in to PostgreSQL as app_forecast.
FROM python:3.13-slim
WORKDIR /job
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd --system --no-create-home forecast
COPY forecast.py .
USER forecast
CMD ["python", "forecast.py", "--nightly"]
