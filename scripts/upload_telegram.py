import os
import re
import asyncio
import glob
import subprocess
import tempfile
from telethon import TelegramClient
from telethon.sessions import StringSession

# Environment variables from Woodpecker secrets
API_ID = int(os.environ.get('TG_API_ID', 0))
API_HASH = os.environ.get('TG_API_HASH')
# Use Bot Token instead of User Session
BOT_TOKEN = os.environ.get('TG_BOT_TOKEN')
TG_CHAT_ID = os.environ.get('TG_CHAT_ID', '0')

# Try to parse CHAT_ID as int, otherwise keep as string (for usernames)
try:
    CHAT_ID = int(TG_CHAT_ID)
except ValueError:
    CHAT_ID = TG_CHAT_ID

# GitLab CI environment variables
COMMIT_AUTHOR = os.environ.get('CI_COMMIT_AUTHOR', 'Unknown')
COMMIT_SHA = os.environ.get('CI_COMMIT_SHA', 'none')[:8]
REPO_NAME = os.environ.get('CI_PROJECT_NAME', 'ProtonVPN-Next')
BRANCH = os.environ.get('CI_COMMIT_BRANCH', 'unknown')
EVENT = os.environ.get('CI_PIPELINE_SOURCE', 'manual')
TAG = os.environ.get('CI_COMMIT_TAG')

# Telegram limits media captions to 1024 characters; keep headroom for Markdown entities.
CAPTION_LIMIT = 1000


def read_changelog(path='changelog.txt'):
    """Returns the full changelog text, or an empty string when it is missing or unreadable."""
    if not os.path.exists(path):
        return ""
    try:
        with open(path, 'r', encoding='utf-8') as f:
            return f.read().strip()
    except Exception as e:
        print(f"Error reading {path}: {e}")
        return ""


def changelog_fits_caption(changelog, limit=CAPTION_LIMIT):
    """True when the changelog can be sent as the APK caption without truncation."""
    return len(changelog) <= limit


def changelog_file_name(tag):
    """File name for the changelog attachment; the tag is sanitised for file systems."""
    safe_tag = re.sub(r'[^A-Za-z0-9._-]+', '_', tag or 'unknown').strip('._') or 'unknown'
    return f"changelog-{safe_tag}.txt"


def long_changelog_caption(tag, flavor, build_type, file_name):
    """Short APK caption used when the full changelog goes out as a separate file."""
    return (
        f"📦 **{REPO_NAME} {tag}** ({flavor} {build_type})\n"
        f"📝 **Changelog:** `{file_name}`"
    )

def get_commit_summary():
    """
    Returns a summary of commits. If it's a push event, it looks at the last 10 commits
    and groups all consecutive commits by the same author to provide a batch summary.
    """
    event = os.environ.get('CI_PIPELINE_SOURCE')
    author = os.environ.get('CI_COMMIT_AUTHOR')
    full_message = os.environ.get('CI_COMMIT_MESSAGE', 'No message')
    # Default to the first line of the current commit message
    default_msg = full_message.split('\n')[0].strip()

    if event == 'push' and author:
        try:
            # Get last 10 commits with author and subject
            # Format: AuthorName|Subject
            log_output = subprocess.check_output(
                ['git', 'log', '-10', '--pretty=format:%an|%s'],
                stderr=subprocess.DEVNULL,
                text=True
            ).strip()

            if log_output:
                lines = log_output.split('\n')
                relevant_messages = []
                for line in lines:
                    if '|' in line:
                        commit_author, subject = line.split('|', 1)
                        # Woodpecker author might be 'Name <email>', git %an is 'Name'
                        # Or they might match exactly. We check if author contains commit_author or vice-versa.
                        if commit_author in author or author in commit_author:
                            relevant_messages.append(subject)
                        else:
                            # Stop if we hit a commit by a different author
                            break

                if len(relevant_messages) > 1:
                    # Reverse to chronological order: oldest to newest
                    relevant_messages.reverse()
                    return "\n" + "\n".join([f"  • {m}" for m in relevant_messages])
                elif len(relevant_messages) == 1:
                    return relevant_messages[0]
        except Exception:
            # Fallback to default if git command fails
            pass

    return default_msg

async def main():
    if not all([API_ID, API_HASH, BOT_TOKEN, CHAT_ID]):
        print("Error: Missing Telegram configuration secrets (API_ID, API_HASH, BOT_TOKEN, TG_CHAT_ID)!")
        return

    # Find all APK files (release and debug)
    apk_files = glob.glob('app/build/outputs/apk/**/*.apk', recursive=True)
    if not apk_files:
        print("Error: No APK files found!")
        return

    print(f"Connecting to Telegram via Bot and uploading {len(apk_files)} APK(s)...")

    # Use an empty StringSession to keep the session strictly in-memory
    client = TelegramClient(StringSession(''), API_ID, API_HASH)

    # Authenticate using the Bot Token
    await client.start(bot_token=BOT_TOKEN)

    commit_summary = get_commit_summary()
    commit_label = "Commits" if "\n" in commit_summary else "Commit"

    # Use the AI-generated changelog for tags (releases/pre-releases) if available.
    # Short changelogs stay in the caption; long ones are sent in full as a .txt file.
    ai_changelog = read_changelog() if TAG else ""
    changelog_as_file = bool(ai_changelog) and not changelog_fits_caption(ai_changelog)
    changelog_name = changelog_file_name(TAG)

    for apk_path in apk_files:
        file_name = os.path.basename(apk_path)

        # Extract flavor and build type from path: app/build/outputs/apk/<flavor>/<build_type>/...
        path_parts = apk_path.split(os.sep)
        # Assuming structure: app, build, outputs, apk, flavor, build_type, filename
        if len(path_parts) >= 3:
            flavor = path_parts[-3].upper()
            build_type = path_parts[-2].upper()
        else:
            is_debug = "debug" in apk_path.lower()
            build_type = "DEBUG" if is_debug else "RELEASE"
            flavor = "UNKNOWN"

        tag_str = f"\n🏷️ **Tag:** `{TAG}`" if TAG else ""

        if changelog_as_file:
            caption = long_changelog_caption(TAG, flavor, build_type, changelog_name)
        elif ai_changelog:
            caption = ai_changelog
        else:
            caption = (
                f"🚀 **New Build ({flavor} {build_type}): {REPO_NAME}**\n\n"
                f"📝 **{commit_label}:** {commit_summary}\n"
                f"👤 **Author:** {COMMIT_AUTHOR}\n"
                f"🌿 **Branch:** `{BRANCH}`{tag_str}\n"
                f"🔢 **Hash:** `{COMMIT_SHA}`\n"
                f"⚡ **Event:** `{EVENT.upper()}`"
            )

        try:
            print(f"Uploading {file_name} to {CHAT_ID}...")
            # We try to send directly using the CHAT_ID (int or str)
            await client.send_file(
                CHAT_ID,
                apk_path,
                caption=caption,
                parse_mode='md'
            )
            print(f"Upload successful: {file_name}")
        except Exception as e:
            print(f"Error during upload of {file_name}: {e}")
            if isinstance(CHAT_ID, int) and CHAT_ID > 0:
                print(f"💡 IMPORTANT: Your Chat ID {CHAT_ID} looks like a Channel ID.")
                print(f"Try changing TG_CHAT_ID to -100{CHAT_ID} in your Woodpecker CI secrets.")
            print("\n💡 Troubleshooting:")
            print("1. If CHAT_ID is a user, they MUST send /start to the bot first.")
            print("2. If CHAT_ID is a channel/group, ensure it starts with '-' or '-100'.")
            print("3. Ensure the Bot is an administrator in the channel/group with 'Post Messages' permission.")

    if changelog_as_file:
        await send_changelog_file(client, ai_changelog, changelog_name)

    await client.disconnect()

async def send_changelog_file(client, changelog, file_name):
    """Sends the full changelog as a UTF-8 .txt document (Telegram files have no caption limit)."""
    with tempfile.TemporaryDirectory() as temp_dir:
        path = os.path.join(temp_dir, file_name)
        with open(path, 'w', encoding='utf-8') as f:
            f.write(changelog + "\n")
        try:
            print(f"Uploading {file_name} ({len(changelog)} chars) to {CHAT_ID}...")
            await client.send_file(
                CHAT_ID,
                path,
                caption=f"📝 **Changelog {TAG}**",
                parse_mode='md',
                force_document=True
            )
            print(f"Upload successful: {file_name}")
        except Exception as e:
            print(f"Error during upload of {file_name}: {e}")

if __name__ == '__main__':
    asyncio.run(main())