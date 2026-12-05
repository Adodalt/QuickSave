import requests
import re

url = "https://www.linkedin.com/posts/daniel-adeyemi-a31498437_n8n-aiautomation-workflowautomation-share-7507361955414700032-NWus"

uas = [
    ("Bingbot", "Mozilla/5.0 (compatible; bingbot/2.0; +http://www.bing.com/bingbot.htm)"),
    ("iPhone", "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"),
    ("WhatsApp", "WhatsApp/2.21.12.21 A"),
    ("Telegram", "TelegramBot (like TwitterBot)"),
    ("Slackbot", "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)"),
    ("Discordbot", "Discordbot/2.0; +https://discordapp.com"),
]

for name, ua in uas:
    resp = requests.get(url, headers={'User-Agent': ua}, allow_redirects=True)
    print(f"=== {name} ===")
    print("Status:", resp.status_code)
    print("URL:", resp.url)
    metas = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']', resp.text, re.IGNORECASE)
    print("OG Images:", metas)
    licdn = re.findall(r'https://media\.licdn\.com/[^\s"\'<>]+', resp.text)
    if licdn:
        print("Licdn:", list(set(licdn))[:3])
