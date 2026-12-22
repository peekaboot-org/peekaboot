import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL;
const RATE = Number(__ENV.RATE);
const DURATION = __ENV.DURATION;
const VUS = Number(__ENV.VUS || RATE);
// Defaults match visit-targets.sql.
const VISIT_PET_FIRST = Number(__ENV.VISIT_PET_FIRST || 1001);
const VISIT_PET_COUNT = Number(__ENV.VISIT_PET_COUNT || 5000);

if (!BASE_URL || !RATE || !DURATION || !VUS) {
  throw new Error('BASE_URL, RATE, DURATION and VUS must be set to valid values');
}

export const options = {
  scenarios: {
    mix: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: VUS,
      maxVUs: 2 * VUS,
    },
  },
  thresholds: {
    checks: ['rate==1'],
    dropped_iterations: ['count==0'],
  },
};

// Seed data from spring-petclinic db/postgres/data.sql. A prefix matching one owner
// redirects to that owner, one matching several renders the list.
const LAST_NAMES = [
  { name: 'Davis', status: 200 },
  { name: 'Es', status: 200 },
  { name: 'Franklin', status: 302 },
  { name: 'Coleman', status: 302 },
];
const OWNER_IDS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];

const NO_REDIRECTS = { redirects: 0 };

function pick(list) {
  return list[Math.floor(Math.random() * list.length)];
}

function tagged(kind, extra) {
  return Object.assign({ tags: { kind } }, NO_REDIRECTS, extra);
}

function verify(kind, res, status) {
  check(res, { [`${kind} is ${status}`]: (r) => r.status === status });
}

function findOwners() {
  const { name, status } = pick(LAST_NAMES);
  verify('find owners', http.get(`${BASE_URL}/owners?lastName=${name}`, tagged('find_owners')), status);
}

function ownerDetails() {
  const id = pick(OWNER_IDS);
  verify('owner details', http.get(`${BASE_URL}/owners/${id}`, tagged('owner_details')), 200);
}

function vets() {
  verify('vets', http.get(`${BASE_URL}/vets.html`, tagged('vets')), 200);
}

function addVisit() {
  // Spread over seeded pets so no owner page grows during a run; owner id equals pet id there.
  const id = VISIT_PET_FIRST + Math.floor(Math.random() * VISIT_PET_COUNT);
  // The controller rejects dates that are not in the future; this assumes the app runs in UTC.
  const date = new Date(Date.now() + (1 + Math.floor(Math.random() * 365)) * 86400000)
    .toISOString().slice(0, 10);
  const body = { date, description: 'benchmark visit' };
  verify('add visit',
    http.post(`${BASE_URL}/owners/${id}/pets/${id}/visits/new`, body, tagged('add_visit')), 302);
}

function homeAndStatic() {
  const path = pick(['/', '/', '/', '/resources/images/pets.png']);
  verify('home and static', http.get(`${BASE_URL}${path}`, tagged('home_static')), 200);
}

function createOwner() {
  const n = Math.floor(Math.random() * 1e6);
  const body = {
    firstName: 'Bench',
    lastName: `Bench${n}`,
    address: '1 Benchmark Way',
    city: 'Madison',
    telephone: String(6080000000 + n),
  };
  verify('create owner', http.post(`${BASE_URL}/owners/new`, body, tagged('create_owner')), 302);
}

function oups() {
  const res = http.get(`${BASE_URL}/oups`, {
    tags: { kind: 'oups', expected_error: 'true' },
    responseCallback: http.expectedStatuses(500),
    redirects: 0,
  });
  verify('oups', res, 500);
}

const MIX = [
  [30, findOwners],
  [30, ownerDetails],
  [15, vets],
  [10, addVisit],
  [9, homeAndStatic],
  [5, createOwner],
  [1, oups],
];

export default function () {
  let roll = Math.random() * 100;
  for (const [weight, request] of MIX) {
    if (roll < weight) {
      request();
      return;
    }
    roll -= weight;
  }
  oups();
}
