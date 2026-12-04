import http from 'k6/http';
import { check, sleep } from 'k6';

const rawBaseUrl = __ENV.BASE_URL || '';
if (!rawBaseUrl) {
	throw new Error('BASE_URL environment variable is required');
}

const baseUrl = rawBaseUrl.replace(/\/+$/, '');
const realm = __ENV.UDAN_REALM || 'UDAN';
const authToken = __ENV.AUTH_TOKEN || '';
const domain = __ENV.SEARCH_DOMAIN || 'example.com';
const query = __ENV.SEARCH_QUERY || '';

export const options = {
	vus: Number(__ENV.VUS || 5),
	duration: __ENV.DURATION || '30s',
	thresholds: {
		http_req_failed: ['rate<0.01'],
		'http_req_duration{expected_response:true}': ['p(95)<500'],
	},
};

export default function () {
	const commonHeaders = {
		'UDAN-Realm': realm,
	};

	const sessionRes = http.get(`${baseUrl}/api/user/getsessionkey`, {
		headers: commonHeaders,
	});
	check(sessionRes, {
		'getsessionkey status is 200': (r) => r.status === 200,
		'getsessionkey returns 20-char key': (r) => /^[A-Za-z0-9]{20}$/.test((r.body || '').trim()),
	});

	const searchUrl = `${baseUrl}/api/search/all?domain=${encodeURIComponent(domain)}&userSessionId=k6-smoke&query=${encodeURIComponent(query)}`;
	if (authToken) {
		const authRes = http.get(searchUrl, {
			headers: {
				'UDAN-Realm': realm,
				Authorization: `Bearer ${authToken}`,
			},
		});
		check(authRes, {
			'authenticated search status is 200': (r) => r.status === 200,
		});
	} else {
		const unauthRes = http.get(searchUrl, {
			headers: commonHeaders,
			responseCallback: http.expectedStatuses(401),
		});
		check(unauthRes, {
			'unauthenticated search fails closed with 401': (r) => r.status === 401,
		});
	}

	sleep(0.5);
}
