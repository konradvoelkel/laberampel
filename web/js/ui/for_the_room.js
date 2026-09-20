// "For the room" (DEVELOPMENT_PLAN.md §32): the one page addressed to the people who did not
// open the app. Five paragraphs, large type, the same wording as ForTheRoomActivity.
import { applyTranslations, detectLanguage, setLanguage, t } from '../i18n.js';

const lang = setLanguage(detectLanguage());
applyTranslations(document);
document.title = `${t('app_name')} — ${t('for_the_room_title')}`;
const select = document.getElementById('langSelect');
select.value = lang;
select.addEventListener('change', () => {
  const url = new URL(location.href);
  url.searchParams.set('lang', select.value);
  location.href = url.toString();
});
