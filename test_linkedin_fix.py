import requests
import re

url = "https://www.linkedin.com/posts/daniel-adeyemi-a31498437_n8n-aiautomation-workflowautomation-share-7507361955414700032-NWus"

headers = {
    'User-Agent': 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.2.1 Safari/605.1.15',
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
    'Accept-Language': 'en-US,en;q=0.9',
    'Sec-Fetch-Dest': 'document',
    'Sec-Fetch-Mode': 'navigate',
    'Sec-Fetch-Site': 'none',
}

resp = requests.get(url, headers=headers)
print("Status:", resp.status_code)
print("Final URL:", resp.url)

og = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']', resp.text, re.IGNORECASE)
print("OG IMAGES:", og)

licdn = re.findall(r'https://media\.licdn\.com/[^\s"\'<>]+', resp.text)
print("LICDN MATCHES:", len(licdn), set(licdn))
